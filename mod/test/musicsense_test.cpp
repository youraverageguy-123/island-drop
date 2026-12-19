// Tests namespace MusicSense (extracted from the mod by musicsense.mjs): the Song Map, ad-libs, the vocal
// meter and the beat clock, on made-up lyrics and synthetic audio.
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <functional>
#include <cwctype>
#include <random>
#include <string>
#include <vector>

struct LyricsLine {
    int64_t timeMs = -1;
    std::wstring text;
    int64_t endMs = -1;
};

#include "build/musicsense.inc"

static int failures = 0;
static void Check(bool ok, const char* what) {
    std::printf("  %s %s\n", ok ? "ok  " : "FAIL", what);
    if (!ok) ++failures;
}

static std::vector<LyricsLine> Song() {
    const std::pair<int64_t, const wchar_t*> v[] = {
        {8000, L"Streetlights hum a quiet tune"},       {11200, L"We were dancing on the roof"},
        {14400, L"Paper lanterns, burning slow"},       {17600, L"Every one a wish we never told"},
        {22000, L"Hold on, hold on to the afterglow"},  {25200, L"Don't let the morning take it slow"},
        {28400, L"I'm never going back (no, no)"},      {31600, L"Hold on, hold on to the afterglow"},
        {35000, L""},
        {40000, L"Morning comes and takes it all away"}, {43200, L"Still I hear you say"},
        {46400, L"Paper lanterns in the rain"},          {49000, L"Every one a wish I'd make again"},
        {52000, L"Hold on, hold on to the afterglow"},  {55200, L"Dont let the morning take it slow"},
        {58400, L"I'm never going back (oh no)"},       {61600, L"Hold on, hold on to the afterglow"},
        {65000, L""},
        {70000, L"And the city lights keep falling"},   {73200, L"Like the rain upon the window glass"},
        {77000, L""},
        {82000, L"Hold on, hold on to the afterglow"},  {85200, L"Don't let the morning take it slow"},
        {88400, L"I'm never ever going back (no, no)"}, {91600, L"Hold on, hold on to the afterglow"},
        {95000, L""},
    };
    std::vector<LyricsLine> out;
    for (auto& [t, s] : v) out.push_back(LyricsLine{t, s});
    return out;
}

static const char* Name(MusicSense::Part p) {
    switch (p) {
        case MusicSense::Part::Intro: return "Intro";
        case MusicSense::Part::Verse: return "Verse";
        case MusicSense::Part::Chorus: return "Chorus";
        case MusicSense::Part::Bridge: return "Bridge";
        case MusicSense::Part::Break: return "Break";
        case MusicSense::Part::Outro: return "Outro";
    }
    return "?";
}

static void SongMapTests() {
    std::printf("Song Map\n");
    using MusicSense::Part;
    const auto map = MusicSense::BuildMap(Song(), 100000);
    std::string got;
    for (const auto& s : map) {
        got += Name(s.part);
        got += ' ';
    }
    std::printf("    %s\n", got.c_str());
    Check(got == "Intro Verse Chorus Break Verse Chorus Break Bridge Break Chorus Outro ", "verse / chorus / bridge layout");
    bool ordered = !map.empty() && map.front().startMs == 0 && map.back().endMs == 100000;
    for (size_t i = 1; i < map.size(); ++i) ordered = ordered && map[i].startMs >= map[i - 1].endMs - 1 && map[i].endMs > map[i].startMs;
    Check(ordered, "sections are in order, cover the song and don't overlap");
    Check(map.size() > 2 && map[2].startMs == 22000 && map[2].firstLine == 4, "the first chorus starts at its first line");
    Check(MusicSense::NextChorus(map, 41000) == 52000, "next chorus from the second verse");
    Check(MusicSense::NextChorus(map, 52500) == 82000, "inside a chorus, the next one after it");
    Check(MusicSense::NextChorus(map, 83000) == -1, "no chorus after the last");

    // Nothing repeats: no map.
    std::vector<LyricsLine> plain;
    for (int i = 0; i < 12; ++i) plain.push_back(LyricsLine{i * 3000, L"line number " + std::to_wstring(i) + L" of a song that never repeats"});
    Check(MusicSense::BuildMap(plain, 40000).empty(), "no repeats: no map");
    // Unsynced: no map.
    auto unsynced = Song();
    unsynced[3].timeMs = -1;
    Check(MusicSense::BuildMap(unsynced, 100000).empty(), "unsynced lyrics: no map");
    // A hook line repeated alone is not a chorus.
    std::vector<LyricsLine> hook;
    for (int i = 0; i < 10; ++i) hook.push_back(LyricsLine{i * 3000, i % 3 == 0 ? L"yeah yeah" : L"different words " + std::to_wstring(i)});
    Check(MusicSense::BuildMap(hook, 40000).empty(), "a lone repeated hook is no chorus");

    std::printf("Lines\n");
    Check(MusicSense::SameLine(MusicSense::Tokens(L"Don't let the morning take it slow"),
                               MusicSense::Tokens(L"Dont let the morning, take it slow!")), "punctuation and apostrophes ignored");
    Check(MusicSense::SameLine(MusicSense::Tokens(L"I'm never going back (no, no)"),
                               MusicSense::Tokens(L"I'm never ever going back")), "a drifting chorus line still matches");
    Check(!MusicSense::SameLine(MusicSense::Tokens(L"hold on"), MusicSense::Tokens(L"hold me")), "short lines must match exactly");

    std::printf("Ad-libs\n");
    auto a = MusicSense::FindAdLibs(L"I'm never going back (no, no)");
    Check(a.size() == 1 && a[0].start == 21 && a[0].length == 8, "one ad-lib at the end");
    Check(MusicSense::FindAdLibs(L"(Ooh, ooh)").empty(), "a line that is all brackets is a line");
    Check(MusicSense::FindAdLibs(L"Say (say) my (my) name").size() == 2, "two ad-libs in the middle");
    Check(MusicSense::FindAdLibs(L"unclosed (bracket").empty(), "an unclosed bracket is ignored");
}

// Click track: a short decaying noise burst on every beat, loud kick on beats, plus some hiss.
static std::vector<float> Clicks(double bpm, double seconds, double rate, double quietFrom, double quietTo, double offset) {
    std::mt19937 rng(7);
    std::normal_distribution<float> noise(0.0f, 1.0f);
    std::vector<float> out(size_t(seconds * rate));
    const double period = 60.0 / bpm;
    for (size_t i = 0; i < out.size(); ++i) {
        const double t = i / rate;
        const double ph = std::fmod(t - offset + 100 * period, period);
        const bool quiet = t >= quietFrom && t < quietTo;
        const double env = std::exp(-ph * 30.0);
        double v = 0.01 * noise(rng);
        if (!quiet) v += env * (0.6 * std::sin(2 * 3.14159265 * 60 * ph) + 0.25 * noise(rng));
        else v += 0.05 * std::sin(2 * 3.14159265 * 220 * t);  // a held pad, no drums
        out[i] = float(v);
    }
    return out;
}

static void BeatTests() {
    std::printf("Beat clock\n");
    const double rate = 48000;
    for (double bpm : {90.0, 124.0, 150.0}) {
        const double offset = 0.123;
        const auto x = Clicks(bpm, 20.0, rate, 12.0, 16.0, offset);
        MusicSense::BeatClock c;
        c.Reset(rate);
        double at12 = 0, at16 = 0;
        for (size_t i = 0; i < x.size(); ++i) {
            c.Push(x[i], x[i]);
            if (i == size_t(12 * rate)) at12 = c.Period();
            if (i == size_t(16 * rate)) at16 = c.Period();
        }
        const double want = 60.0 / bpm;
        char label[128];
        std::snprintf(label, sizeof label, "%.0f BPM: tempo within 2%% (got %.1f BPM)", bpm, c.Period() > 0 ? 60.0 / c.Period() : 0.0);
        Check(c.Period() > 0 && std::fabs(c.Period() - want) / want < 0.02, label);
        // Phase: the anchor should sit on a beat (within 30 ms).
        const double err = std::remainder(c.Anchor() - offset, want);
        std::snprintf(label, sizeof label, "%.0f BPM: beats land within 30 ms (off by %.0f ms)", bpm, err * 1000);
        Check(std::fabs(err) < 0.03, label);
        std::snprintf(label, sizeof label, "%.0f BPM: keeps time through 4 quiet seconds", bpm);
        Check(at12 > 0 && at16 > 0 && std::fabs(at16 - want) / want < 0.02, label);
    }
    // Silence: no tempo.
    MusicSense::BeatClock s;
    s.Reset(rate);
    for (int i = 0; i < int(10 * rate); ++i) s.Push(0, 0);
    Check(s.Period() == 0.0, "silence has no tempo");
    Check(MusicSense::BeatPhase(0.5, 1.0, 1.25) > 0.49 && MusicSense::BeatPhase(0.5, 1.0, 1.25) < 0.51, "beat phase");
}

static void VocalTests() {
    std::printf("Vocal meter\n");
    const double rate = 48000;
    MusicSense::VocalMeter m;
    m.Reset(rate);
    std::mt19937 rng(3);
    std::normal_distribution<float> noise(0.0f, 1.0f);
    // 2 s of a centred "voice" (700 Hz with vibrato) over wide noise, then 2 s of the wide noise alone.
    float voiced = 0, alone = 0;
    for (int i = 0; i < int(4 * rate); ++i) {
        const double t = i / rate;
        const float w1 = 0.05f * noise(rng), w2 = 0.05f * noise(rng);
        float v = t < 2.0 ? float(0.3 * std::sin(2 * 3.14159265 * (700 * t + 3 * std::sin(2 * 3.14159265 * 5 * t)))) : 0.0f;
        if (m.Push(v + w1, v + w2)) {
            if (t > 1.5 && t < 2.0) voiced = std::max(voiced, m.Level());
            if (t > 3.5) alone = std::max(alone, m.Level());
        }
    }
    char label[96];
    std::snprintf(label, sizeof label, "a centred voice reads loud (%.2f), wide noise alone reads low (%.2f)", voiced, alone);
    Check(voiced > 0.8f && alone < 0.35f, label);
}

int main() {
    SongMapTests();
    BeatTests();
    VocalTests();
    std::printf(failures ? "%d FAILED\n" : "all passed\n", failures);
    return failures ? 1 : 0;
}
