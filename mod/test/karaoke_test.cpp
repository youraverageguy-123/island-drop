// Checks the karaoke timing and the LRCLIB lyricsfile parser from the mod, built on their own.
// karaoke.mjs extracts them into build/karaoke.inc. Optional arg: an LRCLIB /api/get response saved as
// JSON, to see word timings parsed from a real song.
#include <windows.h>
#include <dwrite.h>
#include <algorithm>
#include <chrono>
#include <climits>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <cwctype>
#include <fstream>
#include <sstream>
#include <string>
#include <utility>
#include <vector>

#include "build/karaoke.inc"

static int g_fail = 0;
static void Check(bool ok, const char* what) {
    std::printf("  %s %s\n", ok ? "ok  " : "FAIL", what);
    if (!ok) ++g_fail;
}

static std::wstring Syllables(const std::wstring& text) {
    std::wstring out;
    for (const auto& u : KaraokeTiming::Units(text)) {
        if (!out.empty()) out += L'|';
        out += text.substr(u.letterBegin, u.letterEnd - u.letterBegin);
    }
    return out;
}

static LyricsLine Line(int64_t t, const std::wstring& text, int64_t endMs = -1) {
    LyricsLine l;
    l.timeMs = t;
    l.text = text;
    l.endMs = endMs;
    return l;
}

static std::wstring Widen(const std::string& s) {
    const int n = MultiByteToWideChar(CP_UTF8, 0, s.c_str(), static_cast<int>(s.size()), nullptr, 0);
    std::wstring w(n, L'\0');
    MultiByteToWideChar(CP_UTF8, 0, s.c_str(), static_cast<int>(s.size()), w.data(), n);
    return w;
}

// The few JSON string escapes LRCLIB uses (\n \" \\ \uXXXX).
static std::wstring JsonField(const std::wstring& json, const wchar_t* key) {
    const std::wstring needle = std::wstring(L"\"") + key + L"\":\"";
    size_t i = json.find(needle);
    if (i == std::wstring::npos) return {};
    i += needle.size();
    std::wstring out;
    for (; i < json.size() && json[i] != L'"'; ++i) {
        if (json[i] != L'\\') { out += json[i]; continue; }
        const wchar_t e = json[++i];
        if (e == L'n') out += L'\n';
        else if (e == L't') out += L'\t';
        else if (e == L'u') { out += static_cast<wchar_t>(wcstoul(json.substr(i + 1, 4).c_str(), nullptr, 16)); i += 4; }
        else out += e;
    }
    return out;
}

// ── hostile input ────────────────────────────────────────────────────────────
// The lyricsfile comes from LRCLIB (user-submitted) and the cache files from disk (any process): every
// parsed line must satisfy what the renderer assumes, and the timing must stay inside the text.

static uint64_t g_rng = 0x9E3779B97F4A7C15ULL;
static uint32_t Rand() {
    g_rng ^= g_rng << 13;
    g_rng ^= g_rng >> 7;
    g_rng ^= g_rng << 17;
    return static_cast<uint32_t>(g_rng >> 16);
}
static uint32_t Rand(uint32_t n) { return n ? Rand() % n : 0; }

// What KaraokeTiming and the views rely on. Returns a description of the first broken rule, or null.
static const char* BrokenLine(const LyricsLine& l, bool fromLyricsFile) {
    if (fromLyricsFile && (l.timeMs < 0 || l.timeMs > LyricsFileYaml::kMaxMs)) return "line start out of range";
    if (l.endMs != -1 && l.endMs <= l.timeMs) return "end before start";
    if (fromLyricsFile && l.endMs > LyricsFileYaml::kMaxMs) return "end out of range";
    for (size_t w = 0; w < l.words.size(); ++w) {
        if (l.words[w].charStart > l.text.size()) return "word past the end of the text";
        if (w && l.words[w].charStart < l.words[w - 1].charStart) return "word starts go backwards";
        if (w && l.words[w].startMs < l.words[w - 1].startMs) return "word times go backwards";
        if (l.words[w].startMs < 0) return "negative word time";
    }
    if (fromLyricsFile && !l.words.empty() && l.words.front().charStart != 0) return "first word not at 0";
    for (wchar_t c : l.text) {
        if (fromLyricsFile && c < 0x20) return "control character in the text";
    }
    return nullptr;
}

// Runs the timing over a line at many positions: the lit count must be finite and within the text.
static bool TimingInRange(const LyricsLine& l, int64_t nextMs) {
    const int64_t base = l.timeMs;
    const int64_t probes[] = {INT64_MIN / 4, -1, 0, base - 1, base, base + 1, base + 137, base + 999,
                              base + 5000, l.endMs, l.endMs + 1, nextMs, nextMs + 3000, INT64_MAX / 4};
    for (int64_t pos : probes) {
        const double v = KaraokeTiming::LitChars(l, nextMs, 0.3, pos);
        if (!std::isfinite(v) || v < 0.0 || v > static_cast<double>(l.text.size()) + 1e-6) return false;
    }
    for (const LyricsWord& w : l.words) {
        for (int64_t d : {-1, 0, 1, 250, 2000}) {
            const double v = KaraokeTiming::LitChars(l, nextMs, 0.3, w.startMs + d);
            if (!std::isfinite(v) || v < 0.0 || v > static_cast<double>(l.text.size()) + 1e-6) return false;
        }
    }
    return true;
}

static bool CheckLines(const std::vector<LyricsLine>& lines, bool fromLyricsFile, std::string* why) {
    for (size_t i = 0; i < lines.size(); ++i) {
        if (const char* b = BrokenLine(lines[i], fromLyricsFile)) {
            *why = b;
            return false;
        }
        const int64_t next = i + 1 < lines.size() ? lines[i + 1].timeMs : lines[i].timeMs + 4000;
        if (!TimingInRange(lines[i], next)) {
            *why = "lit characters outside the text";
            return false;
        }
    }
    if (fromLyricsFile) {
        for (size_t i = 1; i < lines.size(); ++i) {
            if (lines[i].timeMs < lines[i - 1].timeMs) {
                *why = "lines not sorted";
                return false;
            }
        }
    }
    const double pace = KaraokeTiming::SongPace(lines);
    if (!std::isfinite(pace) || pace <= 0.0) {
        *why = "bad song pace";
        return false;
    }
    return true;
}

static std::wstring RandomNumber() {
    static const wchar_t* kNums[] = {L"0", L"1", L"-1", L"500", L"1600", L"4000", L"86400000", L"86400001",
                                     L"9223372036854775807", L"-9223372036854775808", L"99999999999999999999",
                                     L"abc", L"", L" 12", L"1e9", L"0x10", L"+7", L"3.5"};
    if (Rand(3) == 0) return std::to_wstring(Rand(20000));
    return kNums[Rand(ARRAYSIZE(kNums))];
}

static std::wstring RandomScalar() {
    static const wchar_t kChars[] = L"ab c'\"\\uD8x0é我 -:\t";
    std::wstring s;
    const uint32_t n = Rand(4) == 0 ? Rand(200) : Rand(12);
    for (uint32_t i = 0; i < n; ++i) {
        if (Rand(12) == 0) {
            static const wchar_t* kEsc[] = {L"\\u0000", L"\\uD800", L"\\uDFFF", L"\\u00e9", L"\\u12", L"\\u-001",
                                            L"\\u+0041", L"\\u 041", L"\\", L"\\n", L"''"};
            s += kEsc[Rand(ARRAYSIZE(kEsc))];
        } else {
            s += kChars[Rand(ARRAYSIZE(kChars) - 1)];
        }
    }
    switch (Rand(3)) {
        case 0: return L"'" + s + L"'";
        case 1: return L"\"" + s + L"\"";
        default: return s;
    }
}

static std::wstring RandomYaml() {
    std::wstring y = Rand(8) ? L"version: '1.0'\nlines:\n" : L"lines:\n";
    const uint32_t lines = Rand(12);
    for (uint32_t i = 0; i < lines; ++i) {
        const std::wstring ind(Rand(10) == 0 ? Rand(4) : 0, L' ');
        y += ind + L"- text: " + RandomScalar() + L"\n";
        const uint32_t fields = Rand(6);
        for (uint32_t f = 0; f < fields; ++f) {
            switch (Rand(5)) {
                case 0: y += ind + L"  start_ms: " + RandomNumber() + L"\n"; break;
                case 1: y += ind + L"  end_ms: " + RandomNumber() + L"\n"; break;
                case 2: y += ind + L"  text: " + RandomScalar() + L"\n"; break;
                default: {
                    y += ind + L"  words:\n";
                    const uint32_t words = Rand(8);
                    for (uint32_t w = 0; w < words; ++w) {
                        y += ind + std::wstring(2 + Rand(3), L' ') + L"- text: " + RandomScalar() + L"\n";
                        if (Rand(6)) y += ind + std::wstring(4 + Rand(2), L' ') + L"start_ms: " + RandomNumber() + L"\n";
                    }
                }
            }
        }
        if (Rand(10) == 0) y += L"metadata:\n  x: 1\n" + std::wstring(Rand(2) ? L"lines:\n" : L"");
    }
    return y;
}

static std::wstring Mutate(std::wstring s) {
    const uint32_t edits = 1 + Rand(6);
    for (uint32_t e = 0; e < edits && !s.empty(); ++e) {
        const size_t at = Rand(static_cast<uint32_t>(s.size()));
        switch (Rand(6)) {
            case 0: s.erase(at, 1 + Rand(20)); break;
            case 1: s.insert(at, 1, static_cast<wchar_t>(Rand(2) ? Rand(128) : Rand(0x10000))); break;
            case 2: s.insert(at, RandomScalar()); break;
            case 3: s[at] = L"0123456789-\n '\"\\"[Rand(15)]; break;
            case 4: {  // duplicate a chunk (repeated lines / words)
                const size_t len = std::min<size_t>(s.size() - at, 1 + Rand(120));
                const std::wstring chunk = s.substr(at, len);
                s.insert(Rand(static_cast<uint32_t>(s.size())), chunk);
                break;
            }
            default: s.insert(at, L"\n  start_ms: " + RandomNumber() + L"\n"); break;
        }
    }
    return s;
}

#ifdef KARAOKE_CHECKED
constexpr double kSlowSec = 60.0;  // checked builds make the CPU checks meaningless; only safety is checked
#else
constexpr double kSlowSec = 3.0;
#endif

static double Seconds(const std::chrono::steady_clock::time_point& t0) {
    return std::chrono::duration<double>(std::chrono::steady_clock::now() - t0).count();
}

static void HostileTests(const std::wstring& seedYaml) {
    using namespace KaraokeTiming;
    std::printf("hostile lyricsfile input\n");
    {
        const auto big = ParseLyricsFile(L"lines:\n- text: a\n  start_ms: 9223372036854775807\n  end_ms: 9223372036854775807\n");
        Check(big.empty(), "a start time past a day is rejected (no int64 overflow in the gap math)");
        const auto end = ParseLyricsFile(L"lines:\n- text: a\n  start_ms: 10\n  end_ms: 9223372036854775807\n"
                                         L"- text: b\n  start_ms: 20000\n");
        Check(end.size() == 2 && end[0].endMs == -1, "a huge end time is dropped, so no break line at endMs + 800");
        const auto esc = ParseLyricsFile(L"lines:\n- text: \"a\\u0000b\\uD800c\\u12\\u-001\\u+041\"\n  start_ms: 1\n");
        Check(esc.size() == 1 && esc[0].text.find(L'\0') == std::wstring::npos &&
                  esc[0].text == std::wstring(L"ab") + wchar_t(0xD800) + L"cu12u-001u+041",
              "\\u escapes: NUL dropped, non-hex digits taken literally");
        const auto ctl = ParseLyricsFile(L"lines:\n- text: \"a\\tb\\nc\"\n  start_ms: 1\n");
        Check(ctl.size() == 1 && ctl[0].text == L"a b c", "control characters in a line become spaces");
        const auto negWord = ParseLyricsFile(L"lines:\n- text: a b\n  start_ms: 0\n  words:\n  - text: a\n  - text: b\n    start_ms: 5\n");
        Check(negWord.size() == 1 && negWord[0].words.empty(), "a word without a start time drops the word timing");
    }
    {
        std::wstring y = L"lines:\n";
        for (int i = 0; i < 5001; ++i) y += L"- text: x\n  start_ms: " + std::to_wstring(i) + L"\n";
        Check(ParseLyricsFile(y).empty(), "more than 5000 lines is not a song");
        std::wstring w = L"lines:\n- text: ";
        std::wstring words;
        for (int i = 0; i < 301; ++i) {
            w += L"w ";
            words += L"  - text: w\n    start_ms: " + std::to_wstring(i) + L"\n";
        }
        const auto many = ParseLyricsFile(w + L"\n  start_ms: 0\n  end_ms: 9000\n  words:\n" + words);
        Check(many.size() == 1 && many[0].words.empty() && many[0].timeMs == 0 && many[0].endMs == 9000,
              "more than 300 words: line timing only, and the extra words' start_ms don't leak into the line");
    }
    {
        // Quadratic search: long runs of one letter, with words that almost match everywhere.
        const auto t0 = std::chrono::steady_clock::now();
        std::wstring y = L"lines:\n";
        const std::wstring text(1000, L'a');
        const std::wstring word = std::wstring(79, L'a') + L"b";
        size_t lines = 0;
        while (y.size() < 3500000) {
            y += L"- text: " + text + L"\n  start_ms: " + std::to_wstring(lines++) + L"\n  words:\n";
            for (int k = 0; k < 3; ++k) y += L"  - text: " + word + L"\n    start_ms: 1\n";
        }
        const auto r = ParseLyricsFile(y);
        const double s = Seconds(t0);
        char label[120];
        std::snprintf(label, sizeof(label), "3.5 MB of near-miss words parses in %.2f s (< %.0f s)", s, kSlowSec);
        Check(s < kSlowSec && r.size() == lines, label);
        const auto t1 = std::chrono::steady_clock::now();
        std::wstring z = L"lines:\n";
        while (z.size() < 3500000) z += L"- \n";
        const auto rz = ParseLyricsFile(z);
        const double sz = Seconds(t1);
        std::snprintf(label, sizeof(label), "3.5 MB of empty items parses in %.2f s and is rejected", sz);
        Check(rz.empty() && sz < kSlowSec, label);
    }

    std::printf("hostile word timing\n");
    {
        bool ok = true;
        auto make = [](const std::wstring& text, std::vector<std::pair<int64_t, uint32_t>> ws, int64_t endMs) {
            LyricsLine l;
            l.timeMs = 1000;
            l.endMs = endMs;
            l.text = text;
            for (auto [ms, ch] : ws) l.words.push_back(LyricsWord{ch, ms});
            return l;
        };
        const LyricsLine cases[] = {
            make(L"", {{1000, 0}, {1100, 5}}, 2000),                       // empty text with words
            make(L"x", {{1000, 0}}, -1),                                   // 1-char line
            make(L"x", {{1000, 7}, {1000, 9}}, 1500),                      // starts past the end
            make(L"hello world", {{1000, 6}, {1200, 2}, {1300, 0}}, 2000), // starts going backwards
            make(L"hello world", {{1000, 0}, {1000, 0}, {1000, 11}}, -1),  // duplicate times
            make(L"   ", {{1000, 0}, {1001, 1}}, 3000),                     // no letters at all
            make(L"ab", {{1000, 0}, {1000000000000000LL, 1}}, -1),         // a far-away word
        };
        for (const LyricsLine& l : cases) ok = ok && TimingInRange(l, 5000) && TimingInRange(l, l.timeMs);
        Check(ok, "lit characters stay inside the text for broken word lists");
        LyricsLine one = Line(0, L"x", 10);
        Check(TimingInRange(one, 1), "one-character line with an end time");
    }

    std::printf("hostile cache files\n");
    {
        LyricsCache::Entry e;
        e.savedAt = 1700000000;
        e.synced = true;
        e.looseKey = L"artist|song";
        e.fullKey = L"artist|song|album|180";
        e.lines = ParseLyricsFile(seedYaml);
        const std::string good = LyricsCache::SerializeEntry(e, L"Song", L"Artist");
        LyricsCache::Entry back;
        Check(LyricsCache::ParseEntry(good, &back) && back.lines.size() == e.lines.size() &&
                  back.lines[0].words.size() == e.lines[0].words.size() &&
                  back.lines[0].words[3].charStart == e.lines[0].words[3].charStart &&
                  back.lines[0].endMs == e.lines[0].endMs,
              "v2 entry round-trips with end times and words");
        Check(!back.extrasTried, "extra sources not tried unless marked");
        e.extrasTried = true;
        Check(LyricsCache::ParseEntry(LyricsCache::SerializeEntry(e, L"Song", L"Artist"), &back) && back.extrasTried,
              "the 'extra sources tried' mark round-trips");
        e.extrasTried = false;
        const std::string head = good.substr(0, good.find("---\n") + 4);
        auto parse = [&](const std::string& body, LyricsCache::Entry* out) { return LyricsCache::ParseEntry(head + body, out); };
        LyricsCache::Entry t;
        Check(!parse("100\t200\t0:0,5:9\tabc\n", &t), "a word past the end of the text rejects the file");
        Check(parse("100\t200\t300:4,200:2,0:0\tab cd\n", &t) && t.lines[0].words.empty(),
              "word starts / times going backwards: words dropped");
        Check(parse("9223372036854775807\t9223372036854775807\t9223372036854775807:0\tab\n", &t) &&
                  t.lines[0].timeMs <= 1000000000000000LL && t.lines[0].endMs == -1 && t.lines[0].words.empty(),
              "huge times are clamped / dropped");
        Check(parse("-9223372036854775807\t-5\t-1:0\tab\n", &t) && t.lines[0].timeMs >= -1000000000000000LL &&
                  t.lines[0].words.empty(),
              "huge negative times are clamped, negative word times dropped");
        Check(!parse("100\t200\t1:4294967296\tab\n", &t) && !parse("100\t200\t1:-1\tab\n", &t),
              "an overflowing or negative char index rejects the file");

        // Fuzz: mutate a real entry, and every entry that parses must be safe to draw.
        size_t parsed = 0, bad = 0;
        std::string firstWhy;
        for (int i = 0; i < 4000; ++i) {
            std::string body = good.substr(head.size());
            const uint32_t edits = 1 + Rand(5);
            for (uint32_t k = 0; k < edits && !body.empty(); ++k) {
                const size_t at = Rand(static_cast<uint32_t>(body.size()));
                switch (Rand(4)) {
                    case 0: body.erase(at, 1 + Rand(8)); break;
                    case 1: body[at] = "0123456789-:,\t\n9"[Rand(16)]; break;
                    case 2: body.insert(at, std::to_string(static_cast<int64_t>(Rand()) * (Rand(2) ? 1 : -1) * 1000003LL)); break;
                    default: body.insert(at, Rand(2) ? "9223372036854775807" : ",0:0"); break;
                }
            }
            LyricsCache::Entry out;
            if (!parse(body, &out)) continue;
            ++parsed;
            std::string why;
            if (!CheckLines(out.lines, false, &why)) {
                if (!bad++) firstWhy = why;
            }
        }
        char label[160];
        std::snprintf(label, sizeof(label), "4000 mutated cache files: %zu parsed, all safe to draw%s%s", parsed,
                      bad ? " - FIRST: " : "", firstWhy.c_str());
        Check(bad == 0, label);
    }

    std::printf("lyricsfile fuzz\n");
    {
        size_t nonEmpty = 0, withWords = 0, bad = 0;
        std::string firstWhy;
        std::wstring firstInput;
        for (int i = 0; i < 6000; ++i) {
            const std::wstring y = (i % 2) ? Mutate(seedYaml) : (Rand(3) ? RandomYaml() : Mutate(RandomYaml()));
            const std::vector<LyricsLine> r = ParseLyricsFile(y);
            if (!r.empty()) ++nonEmpty;
            for (const auto& l : r) {
                if (!l.words.empty()) {
                    ++withWords;
                    break;
                }
            }
            std::string why;
            if (!CheckLines(r, true, &why) && !bad++) {
                firstWhy = why;
                firstInput = y;
            }
        }
        char label[200];
        std::snprintf(label, sizeof(label), "6000 random / mutated files: %zu parsed (%zu with words), all safe%s%s",
                      nonEmpty, withWords, bad ? " - FIRST: " : "", firstWhy.c_str());
        Check(bad == 0 && nonEmpty > 100 && withWords > 10, label);
        if (bad) std::printf("----\n%ls\n----\n", firstInput.c_str());
    }
}

// ── LRC parser ───────────────────────────────────────────────────────────────
static void LrcTests() {
    std::printf("lrc parser\n");
    auto one = [](const wchar_t* text) { return LrcFormat::Parse(text); };
    {
        const auto l = one(L"[00:12.34]Hello\n[00:12.5]half\n[00:13.345]three digits\n[00:14:56]colon\n[01:02]no fraction");
        Check(l.size() == 5, "five stamped lines");
        Check(l.size() == 5 && l[0].timeMs == 12340, "[00:12.34] = 12.340 s");
        Check(l.size() == 5 && l[1].timeMs == 12500, "[00:12.5] = 12.500 s (not 12.050)");
        Check(l.size() == 5 && l[2].timeMs == 13345, "[00:13.345] = 13.345 s (not 16.45)");
        Check(l.size() == 5 && l[3].timeMs == 14560, "[00:14:56] = 14.560 s");
        Check(l.size() == 5 && l[4].timeMs == 62000, "[01:02] = 62 s");
    }
    {
        const auto l = one(L"[ar:Someone]\r\n[00:30.00][00:10.00]chorus\r\n[00:20.00]verse\r\n");
        Check(l.size() == 3, "one line per stamp, metadata skipped");
        Check(l.size() == 3 && l[0].timeMs == 10000 && l[1].timeMs == 20000 && l[2].timeMs == 30000,
              "lines come out sorted");
        Check(l.size() == 3 && l[0].text == L"chorus" && l[1].text == L"verse", "CRLF is not part of the text");
    }
    {
        const auto l = one(L"[offset:+500]\n[00:10.00]a\n[00:00.20]b");
        Check(l.size() == 2 && l[0].timeMs == 0 && l[1].timeMs == 9500, "[offset:+500] = everything 0.5 s sooner");
        const auto m = one(L"[offset:-250]\n[00:10.00]a");
        Check(m.size() == 1 && m[0].timeMs == 10250, "[offset:-250] = later");
    }
    {
        const auto l = one(L"[00:05.00]<00:05.00>Hold <00:05.60>my <00:06.10>hand<00:07.00>");
        Check(l.size() == 1 && l[0].text == L"Hold my hand", "word stamps are taken out of the text");
        Check(l.size() == 1 && l[0].words.size() == 3, "three timed words");
        if (l.size() == 1 && l[0].words.size() == 3) {
            Check(l[0].words[1].charStart == 5 && l[0].words[1].startMs == 5600, "\"my\" starts at char 5, 5.6 s");
            Check(l[0].words[2].charStart == 8 && l[0].words[2].startMs == 6100, "\"hand\" starts at char 8, 6.1 s");
        }
        const auto p = one(L"[00:05.00]Hold <00:05.60>my hand");
        Check(p.size() == 1 && p[0].words.empty() && p[0].text == L"Hold my hand", "partial word stamps: line timing");
    }
    {
        const auto l = one(L"[00:10.00]\n[xx:yy]junk\n[00:99999999.00]too far\n[12]no colon\n[00:11.00] spaced ");
        Check(l.size() == 2 && l[0].text.empty() && l[1].text == L"spaced", "junk stamps are skipped, blanks kept");
    }
    // Hostile input never breaks what the views rely on.
    bool ok = true;
    static const wchar_t kBits[] = L"[]<>:.,0123456789 \n\roffset:-+abc\xfeff\x00e9";
    for (int n = 0; n < 4000 && ok; ++n) {
        std::wstring t;
        const uint32_t len = Rand(120);
        for (uint32_t i = 0; i < len; ++i) t += kBits[Rand(ARRAYSIZE(kBits) - 1)];
        const auto l = LrcFormat::Parse(t);
        std::string why;
        for (size_t i = 0; i < l.size() && ok; ++i) {
            if (const char* b = BrokenLine(l[i], false)) { ok = false; why = b; }
            if (l[i].timeMs < 0 || l[i].timeMs > LrcFormat::kMaxMs) { ok = false; why = "time out of range"; }
            if (i && l[i].timeMs < l[i - 1].timeMs) { ok = false; why = "not sorted"; }
            const int64_t next = i + 1 < l.size() ? l[i + 1].timeMs : l[i].timeMs + 4000;
            if (ok && !TimingInRange(l[i], next)) { ok = false; why = "lit characters outside the text"; }
        }
        if (!ok) std::printf("    broke (%s) on: %ls\n", why.c_str(), t.c_str());
    }
    Check(ok, "4000 random LRC files parse into valid lines");
}

int wmain(int argc, wchar_t** argv) {
    using namespace KaraokeTiming;
    std::printf("syllables\n");
    struct { const wchar_t* in; const wchar_t* want; } cases[] = {
        {L"loner", L"lo|ner"}, {L"better", L"bet|ter"}, {L"time", L"time"},
        {L"little", L"lit|tle"}, {L"through", L"through"}, {L"don't", L"don't"},
    };
    for (const auto& c : cases) {
        const std::wstring got = Syllables(c.in);
        char label[160];
        std::snprintf(label, sizeof(label), "%ls -> %ls (got %ls)", c.in, c.want, got.c_str());
        Check(got == c.want, label);
    }
    Check(Units(L"Quite a show for a loner in LA").size() == 9, "\"Quite a show for a loner in LA\" has 9 syllables");
    Check(Units(L"我爱你").size() == 3, "one syllable per CJK character");

    std::printf("estimate (line timing only)\n");
    {
        const std::wstring line = L"Quite a show for a loner in LA";
        const double pace = 0.25;
        Check(LitCharsEstimate(line, 0, 12000, pace, 2700) >= line.size() - 0.01,
              "done once the line is sung, not when the next line starts");
        double prev = -1.0;
        bool mono = true;
        for (int ms = 0; ms <= 3000; ms += 10) {
            const double v = LitCharsEstimate(line, 0, 12000, pace, ms);
            if (v + 1e-9 < prev) mono = false;
            prev = v;
        }
        Check(mono, "never moves backwards");
        Check(LitCharsEstimate(line, 0, 1500, pace, 1430) >= line.size() - 0.01, "a fast line finishes before the next one");
        Check(LitChars(Line(0, line, 4000), 12000, 0.1, 3990) < line.size() &&
                  LitChars(Line(0, line, 4000), 12000, 0.1, 4000) >= line.size() - 0.01,
              "with a known end time, the wipe ends exactly at it");
        Check(LitChars(Line(0, L""), 1000, pace, 500) == 0.0, "empty line is safe");
        std::vector<LyricsLine> lines;
        for (int i = 0; i < 10; ++i) lines.push_back(Line(i * 2000, L"one two three four five six seven"));
        Check(std::fabs(SongPace(lines) - 2.0 / TotalWeight(Units(lines[0].text))) < 0.005, "song pace is learned from tight lines");
    }

    std::printf("lyricsfile parser\n");
    const std::wstring yaml =
        L"version: '1.0'\nmetadata:\n  title: Test\n  duration_ms: 60000\nlines:\n"
        L"- text: Paper boats on Sunday\n  start_ms: 1000\n  end_ms: 3500\n  words:\n"
        L"  - text: 'Paper '\n    start_ms: 1000\n  - text: 'boats '\n    start_ms: 1600\n"
        L"  - text: 'on '\n    start_ms: 2100\n  - text: Sunday\n    start_ms: 2400\n"
        L"- text: '''Til we can''t \"see\" it'\n  start_ms: 4000\n  end_ms: 6000\n  words:\n"
        L"  - text: '''Til '\n    start_ms: 4000\n  - text: 'we '\n    start_ms: 4400\n"
        L"  - text: 'can''t '\n    start_ms: 4700\n  - text: '\"see\" '\n    start_ms: 5100\n"
        L"  - text: it\n    start_ms: 5600\n"
        L"- text: \"A line with no words, \\u00e9t\\u00e9\"\n  start_ms: 20000\n  end_ms: 23000\n";
    const std::vector<LyricsLine> parsed = ParseLyricsFile(yaml);
    Check(parsed.size() == 4, "3 lines + 1 instrumental break inserted after the long gap");
    if (parsed.size() == 4) {
        Check(parsed[0].text == L"Paper boats on Sunday" && parsed[0].timeMs == 1000 && parsed[0].endMs == 3500,
              "line text, start and end");
        Check(parsed[0].words.size() == 4 && parsed[0].words[1].startMs == 1600 && parsed[0].words[1].charStart == 6 &&
                  parsed[0].words[3].charStart == 15,
              "word start times and their place in the line");
        Check(parsed[1].text == L"'Til we can't \"see\" it", "single-quoted text with '' and double quotes inside");
        Check(parsed[1].words.size() == 5 && parsed[1].words[2].charStart == 8, "words with apostrophes are found");
        Check(parsed[2].text.empty() && parsed[2].timeMs == 6800, "break line starts 0.8 s after the line ends");
        Check(parsed[3].text == L"A line with no words, été" && parsed[3].words.empty() && parsed[3].endMs == 23000,
              "double-quoted text with \\u escapes; a line without words keeps its end time");
    }
    Check(ParseLyricsFile(L"lines:\n- text: no timing\n").empty(), "a file without start times is rejected");

    std::printf("word timing\n");
    if (parsed.size() == 4) {
        const LyricsLine& l = parsed[0];  // Paper(1000) boats(1600) on(2100) Sunday(2400) end 3500
        Check(LitChars(l, 4000, 0.3, 999) == 0.0, "nothing lit before the first word");
        Check(std::fabs(LitChars(l, 4000, 0.3, 1600) - 6.0) < 0.01, "\"Paper \" fully lit the moment \"boats\" starts");
        const double midBoats = LitChars(l, 4000, 0.3, 1850);
        Check(midBoats > 6.0 && midBoats < 11.0, "halfway through \"boats\", the wipe is inside it");
        Check(LitChars(l, 4000, 0.3, 3500) >= l.text.size() - 0.01, "last word done at the line's end time");
        double prev = -1.0;
        bool mono = true;
        for (int ms = 900; ms <= 3600; ms += 5) {
            const double v = LitChars(l, 4000, 0.3, ms);
            if (v + 1e-9 < prev) mono = false;
            prev = v;
        }
        Check(mono, "word wipe never moves backwards");
        // A long pause after a word doesn't stretch it: "on" (1 syllable) is capped at 0.85 s.
        LyricsLine pause = l;
        pause.words[3].startMs = 6000;
        pause.endMs = 7000;
        Check(std::fabs(LitChars(pause, 9000, 0.3, 2100 + 900) - 15.0) < 0.6, "a pause between words doesn't stretch the word before it");
    }

    HostileTests(yaml);

    if (argc > 1) {
        std::ifstream f(argv[1], std::ios::binary);
        std::stringstream ss;
        ss << f.rdbuf();
        const std::wstring json = Widen(ss.str());
        const std::vector<LyricsLine> real = ParseLyricsFile(JsonField(json, L"lyricsfile"));
        size_t withWords = 0;
        for (const auto& l : real) withWords += l.words.empty() ? 0 : 1;
        std::printf("real song: %zu lines, %zu with word timing\n", real.size(), withWords);
        for (size_t i = 0; i < real.size() && i < 3; ++i) {
            std::printf("  [%6.2fs - %6.2fs] ", real[i].timeMs / 1000.0, real[i].endMs / 1000.0);
            for (size_t w = 0; w < real[i].words.size(); ++w) {
                const size_t b = real[i].words[w].charStart;
                const size_t e = w + 1 < real[i].words.size() ? real[i].words[w + 1].charStart : real[i].text.size();
                std::printf("%ls@%.2f ", real[i].text.substr(b, e - b).c_str(), real[i].words[w].startMs / 1000.0);
            }
            std::printf("\n");
        }
        Check(!real.empty() && withWords > 0, "real lyricsfile parses with word timing");
    }

    LrcTests();

    std::printf(g_fail ? "%d FAILED\n" : "all karaoke checks passed\n", g_fail);
    return g_fail ? 1 : 0;
}
