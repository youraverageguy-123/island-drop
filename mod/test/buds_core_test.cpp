// Unit tests for the mod's Galaxy Buds protocol core. run.mjs extracts the block between
// "==BudsCore begin/end==" into build/buds_core.inc and runs this. Prints "ok …" / "FAIL …" per check.
#include <array>
#include <cstddef>
#include <cstdint>
#include <cstdio>
#include <string>
#include <vector>

#include "build/buds_core.inc"

using namespace BudsCore;

static int failures = 0;
static void Check(bool ok, const char* label) {
    printf("%s %s\n", ok ? "ok" : "FAIL", label);
    if (!ok) ++failures;
}

static std::vector<uint8_t> Hex(const char* s) {
    std::vector<uint8_t> out;
    unsigned v = 0;
    int digits = 0;
    for (; *s; ++s) {
        const char c = *s;
        const int d = (c >= '0' && c <= '9') ? c - '0' : (c >= 'a' && c <= 'f') ? c - 'a' + 10 : -1;
        if (d < 0) continue;
        v = (v << 4) | unsigned(d);
        if (++digits == 2) {
            out.push_back(uint8_t(v));
            v = 0;
            digits = 0;
        }
    }
    return out;
}

struct Got {
    uint8_t id;
    std::vector<uint8_t> payload;
};

static std::vector<Got> ParseAll(Parser& parser, const std::vector<uint8_t>& bytes, size_t chunk) {
    std::vector<Got> got;
    for (size_t i = 0; i < bytes.size(); i += chunk) {
        const size_t n = std::min(chunk, bytes.size() - i);
        parser.Feed(bytes.data() + i, n, [&](uint8_t id, const uint8_t* p, size_t len) {
            got.push_back({id, std::vector<uint8_t>(p, p + len)});
        });
    }
    return got;
}

int main() {
    // Frames the real Buds3 Pro accepted (noise control = ANC, and the "manager info" hello).
    Check(Frame(kSetNoise, {1}) == Hex("fd 04 00 78 01 d1 91 dd"), "noise-control frame matches what the buds accepted");
    Check(Frame(kSetNoise, {2}) == Hex("fd 04 00 78 02 b2 a1 dd"), "ambient frame matches what the buds accepted");
    Check(Frame(kManagerInfo, {1, 1, 34}) == Hex("fd 06 00 88 01 01 22 da 58 dd"), "hello frame matches what the buds accepted");

    // The extended status the Buds3 Pro sent on connect (both in the case, case 98%, EQ 3, noise off).
    const std::vector<uint8_t> ext = Hex(
        "04 08 64 64 01 01 33 62 00 03 ff 32 00 00 54 01 54 01 03 00 04 99 00 04 04 10 01 01 00 00 11 02 00 01 00 01 "
        "00 00 00 01 00 00 01 00 01 00 00 00 00 01 00 01 00 01 00 01 02 00 00 01 00");
    const std::vector<uint8_t> extFrame = Frame(kExtendedStatus, ext);
    {
        Parser parser;
        const auto got = ParseAll(parser, extFrame, extFrame.size());
        Check(got.size() == 1 && got[0].id == kExtendedStatus && got[0].payload == ext, "a whole frame parses back to its payload");
        Reading r;
        Check(Apply(got[0].id, got[0].payload.data(), got[0].payload.size(), &r), "the extended status changes the reading");
        Check(r.left == 100 && r.right == 100 && r.caseLevel == 98, "left 100%, right 100%, case 98%");
        Check(r.placementLeft == 3 && r.placementRight == 3 && InCase(r.placementLeft), "both buds in the case");
        Check(r.eq == 3 && r.touchEnabled == 1 && r.noise == 0, "EQ preset 3, touch enabled, noise off");
        Check(r.touchBits == 0xff, "byte 10 kept whole: touch on, every gesture on");
        Check(TouchLockPayload(uint8_t(r.touchBits), false) == Hex("00 01 01 01 01 01 01"),
              "locking keeps every gesture and only clears 'touch on'");
        Check(!Apply(got[0].id, got[0].payload.data(), got[0].payload.size(), &r), "the same status again changes nothing");
    }
    {
        // Byte by byte, with garbage before it and a second message right behind.
        std::vector<uint8_t> stream = {0x00, 0x13, 0xDD, 0xFD};
        stream.insert(stream.end(), extFrame.begin(), extFrame.end());
        const auto noise = Frame(kNoiseUpdate, Hex("01 33 01 00 09 09 02 02"));
        stream.insert(stream.end(), noise.begin(), noise.end());
        Parser parser;
        const auto got = ParseAll(parser, stream, 1);
        Check(got.size() == 2 && got[0].id == kExtendedStatus && got[1].id == kNoiseUpdate, "split into single bytes, after garbage, two messages arrive");
        Reading r;
        for (const auto& g : got) Apply(g.id, g.payload.data(), g.payload.size(), &r);
        Check(r.noise == 1, "a noise update after the status switches the reading to ANC");
    }
    {
        std::vector<uint8_t> bad = extFrame;
        bad[10] ^= 0x01;  // payload damaged: checksum no longer matches
        std::vector<uint8_t> badEnd = extFrame;
        badEnd.back() = 0x00;
        Parser parser;
        auto got = ParseAll(parser, bad, 7);
        Check(got.empty() && parser.Dropped() >= 1, "a frame with a bad checksum is dropped");
        Parser parser2;
        got = ParseAll(parser2, badEnd, badEnd.size());
        Check(got.empty(), "a frame without its end byte is dropped");
        Parser parser3;
        std::vector<uint8_t> both = bad;
        both.insert(both.end(), extFrame.begin(), extFrame.end());
        got = ParseAll(parser3, both, 5);
        Check(got.size() == 1 && got[0].payload == ext, "a good frame right after a bad one still arrives");
    }
    {
        // Worn, case out of reach: the buds report the case as 0%.
        std::vector<uint8_t> worn = ext;
        worn[6] = 0x11;
        worn[7] = 0;
        worn[12] = 1;
        Reading r;
        Apply(kExtendedStatus, worn.data(), worn.size(), &r);
        Check(r.caseLevel == -1 && r.placementLeft == 1 && r.noise == 1, "worn with the case at 0% shows the case as unknown");
        worn[6] = 0x13;  // right bud back in the case: 0% is real now
        Apply(kExtendedStatus, worn.data(), worn.size(), &r);
        Check(r.caseLevel == 0, "with a bud in the case, 0% is shown");
    }
    {
        // Status update: battery and the charging bits (left 0x10, right 0x04, case 0x01).
        const auto st = Hex("01 55 60 01 01 33 47 15");
        Reading r;
        Check(Apply(kStatusUpdated, st.data(), st.size(), &r), "a status update changes the reading");
        Check(r.left == 85 && r.right == 96 && r.caseLevel == 71, "status: left 85%, right 96%, case 71%");
        Check(r.charging == (1 | 2 | 4), "status: left, right and case charging");
        const auto none = Hex("01 55 60 01 01 33 47 00");
        Apply(kStatusUpdated, none.data(), none.size(), &r);
        Check(r.charging == 0, "status: nothing charging");
    }
    {
        Reading r;
        const auto shortExt = Hex("04 08 64 64 01");
        Check(!Apply(kExtendedStatus, shortExt.data(), shortExt.size(), &r) && r.left == -1, "a truncated status is ignored");
        const auto bogus = Hex("04 08 c8 64 01 01 11 62");
        Apply(kExtendedStatus, bogus.data(), bogus.size(), &r);
        Check(r.left == -1 && r.right == 100, "a battery value over 100 reads as unknown");
        const auto other = Hex("26 01 01");
        Check(!Apply(194, other.data(), other.size(), &r), "unknown messages are ignored");
    }
    {
        // The EQ reply a real Buds3 Pro sent (6 presets x 9 bands); Dynamic matches the phone app exactly.
        const auto eq = Hex(
            "06 09 05 05 04 01 00 00 00 00 00 01 03 04 02 00 00 00 fd fb 02 03 03 00 ff 01 03 05 05 fd ff 01 01 "
            "02 05 04 02 02 ff ff 00 00 01 01 03 05 05 00 00 00 04 04 00 00 02 02");
        EqTable t;
        Check(ParseEqTable(eq.data(), eq.size(), &t) && t.valid, "the EQ reply parses");
        const std::array<int8_t, kEqBands> flat{}, bass{5, 5, 4, 1, 0, 0, 0, 0, 0}, smooth{1, 3, 4, 2, 0, 0, 0, -3, -5},
            dynamic{2, 3, 3, 0, -1, 1, 3, 5, 5}, clear{-3, -1, 1, 1, 2, 5, 4, 2, 2}, treble{-1, -1, 0, 0, 1, 1, 3, 5, 5},
            custom{0, 0, 0, 4, 4, 0, 0, 2, 2};
        Check(t.preset[0] == flat, "Balanced (0) is flat");
        Check(t.preset[1] == bass && t.preset[2] == smooth, "Bass boost (1) and Smooth (2) curves");
        Check(t.preset[3] == dynamic, "Dynamic (3) is +2 +3 +3 0 -1 +1 +3 +5 +5, as in the phone app");
        Check(t.preset[4] == clear && t.preset[5] == treble, "Clear (4) and Treble boost (5) curves");
        Check(t.custom == custom, "the custom curve comes last");
        Check(!ParseEqTable(eq.data(), 30, &t) && !ParseEqTable(Hex("06 0a 00").data(), 3, &t),
              "a short or 10-band reply is refused");
        Check(Frame(kEqData, {}) == Hex("fd 03 00 69 8f fd dd"), "the EQ request matches what the buds answered");
        const std::array<int8_t, kEqBands> gains{-10, -3, 0, 2, 4, 6, 8, 10, 12};
        Check(CustomEqPayload(gains) == Hex("09 f6 fd 00 02 04 06 08 0a 0a"), "custom EQ payload: count, signed gains, clamped to 10");
        // 1000 1011: touch on, tap on, double off, triple on, hold on, call gestures off.
        Check(TouchLockPayload(0x8b, true) == Hex("01 01 00 01 01 00 00"), "touch lock payload follows the byte-10 bit order");
        Check(TouchLockPayload(0x0b, true)[0] == 1 && TouchLockPayload(0xff, false)[0] == 0, "only the first byte is the lock");
    }
    {
        // Garbage only: the buffer never grows without bound.
        Parser parser;
        std::vector<uint8_t> junk(20000, 0xFD);
        const auto got = ParseAll(parser, junk, 997);
        Check(got.empty(), "a flood of frame-start bytes yields nothing and doesn't hang");
    }
    printf(failures ? "%d FAILED\n" : "all buds checks passed\n", failures);
    return failures ? 1 : 0;
}
