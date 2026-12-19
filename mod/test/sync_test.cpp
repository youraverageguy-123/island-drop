// Tests the mod's playback clock and Sync Assist aligner, built on their own. sync.mjs extracts the
// "==PlaybackClock begin/end==" and "==SyncAssist begin/end==" blocks into build/sync.inc.
// Prints "ok …" / "FAIL …" per check and exits non-zero on any failure.
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <vector>

#include "build/sync.inc"

static int g_fail = 0;
static void Check(bool ok, const char* what) {
    std::printf("  %s %s\n", ok ? "ok  " : "FAIL", what);
    if (!ok) ++g_fail;
}

using namespace PlaybackClock;

// ── A fake app ───────────────────────────────────────────────────────────────
// The true position advances in real time; the app reports Position at LastUpdatedTime, refreshing
// it only every `refreshSec` (0 = only on play/pause/seek, like Spotify).
struct FakeApp {
    double truePosMs = 0.0;
    bool playing = true;
    double refreshSec = 0.0;
    double lastRefreshSec = 0.0;
    double reportedPosMs = 0.0;
    double stampSec = 0.0;
    uint64_t track = 1;
    int64_t endMs = 240000;

    void Refresh(double now) {
        reportedPosMs = truePosMs;
        stampSec = now;
        lastRefreshSec = now;
    }
    void Advance(double dt, double now) {
        if (playing) truePosMs += dt * 1000.0;
        if (refreshSec > 0.0 && now - lastRefreshSec >= refreshSec) Refresh(now);
    }
    Reading Read(double now, bool event = false) const {
        Reading r;
        r.nowSec = now;
        r.rawPosMs = static_cast<int64_t>(reportedPosMs);
        r.stampAgeMs = (now - stampSec) * 1000.0;
        r.playing = playing;
        r.endMs = endMs;
        r.track = track;
        r.event = event;
        return r;
    }
};

// Runs `seconds` of real time at 60 fps, reading the app every `pollSec`. Returns the worst error
// between shown and true position after `settleSec`, and the biggest frame-to-frame jump.
struct RunResult {
    double worstError = 0.0;
    double worstJump = 0.0;  // beyond normal advance
};
static RunResult Run(Clock& c, FakeApp& app, double& now, double seconds, double pollSec, double settleSec = 0.0,
                     bool (*hook)(FakeApp&, Clock&, double) = nullptr) {
    RunResult res;
    const double dt = 1.0 / 60.0;
    double nextPoll = now;
    double prevShown = PositionMs(c.state(), now);
    const double start = now;
    for (double t = 0; t < seconds; t += dt) {
        now += dt;
        app.Advance(dt, now);
        bool event = false;
        if (hook) event = hook(app, c, now);
        if (event || now >= nextPoll) {
            c.Feed(app.Read(now, event));
            nextPoll = now + pollSec;
        }
        const double shown = PositionMs(c.state(), now);
        const double expectedStep = app.playing ? dt * 1000.0 : 0.0;
        res.worstJump = std::max(res.worstJump, std::fabs((shown - prevShown) - expectedStep));
        prevShown = shown;
        if (now - start >= settleSec) {
            res.worstError = std::max(res.worstError, std::fabs(shown - app.truePosMs));
        }
    }
    return res;
}

static void ClockTests() {
    std::printf("playback clock\n");
    {
        // Spotify-like: position only refreshed at play; poll every 1.5 s.
        Clock c;
        FakeApp app;
        double now = 100.0;
        app.truePosMs = 5000;
        app.Refresh(now);
        c.Feed(app.Read(now));
        const RunResult r = Run(c, app, now, 60.0, 1.5);
        Check(r.worstError < 50.0, "steady playback stays within 50 ms");
        Check(r.worstJump < 5.0, "steady playback never jumps");
    }
    {
        // Stale readings: the stamp moves forward every poll but Position does not (Spotify quirk).
        Clock c;
        FakeApp app;
        double now = 100.0;
        app.truePosMs = 30000;
        app.Refresh(now);
        c.Feed(app.Read(now));
        auto hook = [](FakeApp& a, Clock&, double t) -> bool {
            static double last = 0;
            if (t - last > 3.0) {  // every 3 s: fresh stamp, old position
                a.stampSec = t;
                last = t;
            }
            return false;
        };
        const RunResult r = Run(c, app, now, 30.0, 1.5, 0.0, hook);
        Check(r.worstError < 50.0, "stale readings are ignored (no jump back)");
        Check(r.worstJump < 5.0, "stale readings cause no visible jump");
    }
    {
        // Browser-like: refreshes every 1 s with 0-150 ms of reporting jitter.
        Clock c;
        FakeApp app;
        app.refreshSec = 1.0;
        double now = 100.0;
        app.truePosMs = 0;
        app.Refresh(now);
        c.Feed(app.Read(now));
        auto hook = [](FakeApp& a, Clock&, double t) -> bool {
            if (a.lastRefreshSec == t) a.reportedPosMs -= std::fmod(t * 7919.0, 150.0);  // reported a bit late
            return false;
        };
        const RunResult r = Run(c, app, now, 60.0, 1.5, 5.0, hook);
        Check(r.worstError < 160.0, "jittery reports stay within the jitter");
        Check(r.worstJump < 3.0, "jittery reports are slewed, not jumped");
    }
    {
        // A seek announced by an event lands at once.
        Clock c;
        FakeApp app;
        double now = 100.0;
        app.truePosMs = 10000;
        app.Refresh(now);
        c.Feed(app.Read(now));
        Run(c, app, now, 5.0, 1.5);
        const uint64_t gen = c.state().generation;
        app.truePosMs = 120000;
        app.Refresh(now);
        const Action a = c.Feed(app.Read(now, true));
        Check(a == Action::Seek, "an announced seek is taken");
        Check(std::fabs(PositionMs(c.state(), now) - 120000) < 1.0, "an announced seek lands exactly");
        Check(c.state().generation == gen + 1, "a seek bumps the generation");
    }
    {
        // A seek without an event needs a second reading that agrees.
        Clock c;
        FakeApp app;
        double now = 100.0;
        app.truePosMs = 10000;
        app.Refresh(now);
        c.Feed(app.Read(now));
        app.truePosMs = 60000;
        app.Refresh(now);
        Check(c.Feed(app.Read(now)) == Action::SeekHeld, "an unannounced jump is held back once");
        now += 1.5;
        app.Advance(1.5, now);
        Check(c.Feed(app.Read(now)) == Action::Seek, "and taken when the next reading agrees");
        Check(std::fabs(PositionMs(c.state(), now) - app.truePosMs) < 5.0, "it lands where the song is");
    }
    {
        // Pause, wait, resume with the stamp still from the pause: the paused time must not count.
        Clock c;
        FakeApp app;
        double now = 100.0;
        app.truePosMs = 50000;
        app.Refresh(now);
        c.Feed(app.Read(now));
        Run(c, app, now, 4.0, 1.5);
        app.playing = false;
        app.Refresh(now);
        c.Feed(app.Read(now));
        Run(c, app, now, 20.0, 1.5);
        const double pausedAt = PositionMs(c.state(), now);
        Check(std::fabs(pausedAt - app.truePosMs) < 5.0, "paused position is exact");
        app.playing = true;  // resumes, but the app has not refreshed its stamp yet
        now += 0.2;
        app.Advance(0.2, now);
        c.Feed(app.Read(now));
        Check(std::fabs(PositionMs(c.state(), now) - app.truePosMs) < 250.0,
              "resume does not add the time spent paused");
        app.Refresh(now);
        const RunResult r = Run(c, app, now, 10.0, 1.5, 3.0);
        Check(r.worstError < 50.0, "and settles after the app refreshes");
    }
    {
        // Next track: a new title resets at once, even though the length is the same.
        Clock c;
        FakeApp app;
        double now = 100.0;
        app.truePosMs = 200000;
        app.Refresh(now);
        c.Feed(app.Read(now));
        app.track = 2;
        app.truePosMs = 0;
        app.Refresh(now);
        Check(c.Feed(app.Read(now)) == Action::NewTrack, "a new title is a new track");
        Check(PositionMs(c.state(), now) < 1.0, "the new track starts at its own position");
        app.track = 2;
        app.endMs = 180000;  // same title, different length (another version): also a new start
        Check(c.Feed(app.Read(now)) == Action::NewTrack, "a different length is a new track");
    }
    {
        // A user seek shows at once and old readings do not pull it back.
        Clock c;
        FakeApp app;
        double now = 100.0;
        app.truePosMs = 20000;
        app.Refresh(now);
        c.Feed(app.Read(now));
        c.UserSeek(90000, now);
        now += 0.3;
        app.Advance(0.3, now);
        Check(c.Feed(app.Read(now, true)) == Action::UserSeekHeld, "a stale reading after a user seek is held");
        Check(std::fabs(PositionMs(c.state(), now) - 90300) < 5.0, "the user seek stays");
    }
    {
        // A stamp from a different clock (days old) must not throw the position off.
        Clock c;
        Reading r;
        r.nowSec = 100;
        r.rawPosMs = 42000;
        r.stampAgeMs = 3.0e9;
        r.playing = true;
        r.endMs = 200000;
        r.track = 7;
        c.Feed(r);
        Check(std::fabs(PositionMs(c.state(), 100) - 42000) < 1.0, "an impossible stamp age is ignored");
    }
}

// ── Sync Assist ──────────────────────────────────────────────────────────────
using namespace SyncAssist;

// A song: lines of 2-4 s singing with 0.5-3 s gaps, a 12 s instrumental in the middle.
static std::vector<Span> MakeSong(uint32_t seed) {
    std::vector<Span> s;
    int64_t t = 8000;
    for (int i = 0; i < 70; ++i) {
        seed = seed * 1664525u + 1013904223u;
        const int64_t len = 1800 + (seed >> 8) % 2200;
        seed = seed * 1664525u + 1013904223u;
        int64_t gap = 400 + (seed >> 8) % 2600;
        if (i == 30) gap = 12000;
        s.push_back({t, t + len});
        t += len + gap;
    }
    return s;
}

// The voice a detector would see: singing where the *true* timing says, plus noise and some
// instrument bleed. trueShiftMs = how far the real singing is from the lyric file (+ = sung later).
static float VoiceAt(const std::vector<Span>& song, double songMs, double trueShiftMs, uint32_t& rng) {
    const double lyricMs = songMs - trueShiftMs;
    bool sung = false;
    for (const Span& sp : song) {
        if (lyricMs >= sp.startMs && lyricMs < sp.endMs) {
            sung = true;
            break;
        }
        if (sp.startMs > lyricMs) break;
    }
    rng = rng * 1664525u + 1013904223u;
    const double noise = ((rng >> 8) % 2000) / 1000.0 - 1.0;  // -1..1
    rng = rng * 1664525u + 1013904223u;
    const double bleed = ((rng >> 8) % 100) < 15 ? 0.8 : 0.0;  // an instrument fooling the detector
    return static_cast<float>(std::clamp((sung ? 0.9 : -0.4) + 0.9 * noise + bleed, -2.0, 2.0));
}

// Plays `seconds` of a song with the lyric file off by `fileErrorMs` (+ = file too early, so the lyrics
// should move later = negative offset). Returns the offset in use at the end, and when it was first
// within 60 ms of the right answer.
struct AssistRun {
    double finalOffset = 0.0;
    double settledAtSec = -1.0;
    double worstStep = 0.0;
    bool locked = false;
};
static AssistRun Assist(double fileErrorMs, double startSec, double seconds, uint32_t seed,
                        double driftPerMin = 0.0) {
    const std::vector<Span> song = MakeSong(seed);
    Aligner al;
    Tracker tr;
    tr.Reset();
    uint32_t rng = seed ^ 0xABCDEFu;
    AssistRun res;
    double nextEstimate = 2.0;
    double prev = 0.0;
    for (int f = 0; f < static_cast<int>(seconds * 1000 / kFrameMs); ++f) {
        const double sec = f * kFrameMs / 1000.0;
        const double songMs = startSec * 1000.0 + f * kFrameMs;
        const double shift = fileErrorMs + driftPerMin * songMs / 60000.0;
        al.Push(songMs, VoiceAt(song, songMs, shift, rng));
        if (sec >= nextEstimate) {
            tr.Feed(al.Find(song));
            nextEstimate += 2.0;
        }
        const double applied = tr.Step(kFrameMs / 1000.0);
        res.worstStep = std::max(res.worstStep, std::fabs(applied - prev));
        prev = applied;
        // Right answer: offset = -shift (singing later than the file -> show lyrics later).
        if (res.settledAtSec < 0 && tr.locked() && std::fabs(applied + shift) < 60.0) res.settledAtSec = sec;
    }
    res.finalOffset = tr.applied();
    res.locked = tr.locked();
    return res;
}

static void AssistTests() {
    std::printf("sync assist\n");
    int converged = 0, quick = 0, total = 0;
    double worstFinal = 0.0, worstStep = 0.0;
    for (double err : {600.0, -900.0, 250.0, -950.0}) {
        for (uint32_t seed = 1; seed <= 6; ++seed) {
            const AssistRun r = Assist(err, 20.0, 60.0, seed);
            ++total;
            const double e = std::fabs(r.finalOffset + err);
            worstFinal = std::max(worstFinal, e);
            worstStep = std::max(worstStep, r.worstStep);
            if (r.locked && e < 60.0) ++converged;
            if (r.settledAtSec >= 0 && r.settledAtSec <= 40.0) ++quick;
        }
    }
    std::printf("    %d/%d converged to within 60 ms, %d/%d within 40 s, worst final error %.0f ms\n",
                converged, total, quick, total, worstFinal);
    Check(converged == total, "every shifted song converges to within 60 ms");
    // Three agreeing estimates are needed before it acts (caution over speed): half settle in 40 s, all in 60 s.
    Check(quick >= total / 2, "half converge within 40 s of playing");
    Check(worstStep <= 40.0 * kFrameMs / 1000.0 + 1e-9, "the offset never moves faster than 40 ms/s");

    {
        // A file off by more than the cap: the far answer is refused, the offset never goes past the cap.
        for (uint32_t seed = 1; seed <= 6; ++seed) {
            const AssistRun r = Assist(-1600.0, 20.0, 60.0, seed);
            Check(std::fabs(r.finalOffset) <= kMaxShiftMs + 1e-9, "a shift never goes past 1 s");
        }
    }
    {
        const AssistRun r = Assist(0.0, 20.0, 60.0, 3);
        Check(r.locked && std::fabs(r.finalOffset) < 60.0, "an in-sync file stays in sync");
    }
    {
        // Slow drift (another cut of the song): 300 ms over 3 minutes.
        const AssistRun r = Assist(-200.0, 20.0, 180.0, 4, 100.0);
        const double want = -(-200.0 + 100.0 * (20.0 + 180.0) / 60.0);
        Check(r.locked && std::fabs(r.finalOffset - want) < 90.0, "a slow drift is followed");
    }
    {
        // Pure noise (no relation to the lyrics): must not lock onto anything.
        const std::vector<Span> song = MakeSong(9);
        Aligner al;
        Tracker tr;
        uint32_t rng = 12345;
        for (int f = 0; f < 90 * 50; ++f) {
            rng = rng * 1664525u + 1013904223u;
            al.Push(20000.0 + f * kFrameMs, static_cast<float>(((rng >> 8) % 2000) / 1000.0 - 1.0));
            if (f % 100 == 99) tr.Feed(al.Find(song));
        }
        Check(!tr.locked(), "noise unrelated to the lyrics never locks");
    }
    {
        // An instrumental stretch (silence) gives no estimates at all.
        const std::vector<Span> song = MakeSong(2);
        Aligner al;
        for (int f = 0; f < kWindowFrames; ++f) al.Push(f * kFrameMs, VoiceDetector::kSilent);
        Check(!al.Find(song).ok, "silence gives no estimate");
    }
    {
        // Voice detector: loud / quiet songs score the same; tonal centred frames score higher.
        VoiceDetector d1, d2;
        float a = 0, b = 0;
        for (int i = 0; i < 600; ++i) {
            const bool voice = (i / 50) % 2 == 0;
            a = d1.Push(voice ? 4.0 : 1.0, 1.0, voice ? 0.2 : 0.7);
            b = d2.Push(voice ? 0.004 : 0.001, 0.001, voice ? 0.2 : 0.7);
        }
        Check(std::fabs(a - b) < 0.05, "voice scores do not depend on loudness");
        VoiceDetector d;
        float voiced = 0, unvoiced = 0;
        for (int i = 0; i < 1200; ++i) {
            const bool voice = (i / 50) % 2 == 0;
            const float s = d.Push(voice ? 4.0 : 1.0, 1.0, voice ? 0.2 : 0.7);
            if (i > 600 && i % 50 == 40) (voice ? voiced : unvoiced) += s;
        }
        Check(voiced > unvoiced + 1.0, "centred, tonal frames score as voice");
        Check(d.Push(1e-14, 1e-14, 0.5) == VoiceDetector::kSilent, "silence is flagged");
    }
}

int main() {
    ClockTests();
    AssistTests();
    std::printf(g_fail ? "\n%d FAILED\n" : "\nall passed\n", g_fail);
    return g_fail ? 1 : 0;
}
