// Tests the mod's 1.5 pure blocks, built on their own. qol.mjs extracts "==SmartAudio begin/end==" and
// "==OneTimeCode begin/end==" into build/qol.inc. Prints "ok …" / "FAIL …" per check; exits non-zero on a failure.
#include <algorithm>
#include <cmath>
#include <cstdio>
#include <cwctype>
#include <map>
#include <string>
#include <vector>

static std::wstring ToLowerCopy(std::wstring s) {
    for (wchar_t& c : s) c = static_cast<wchar_t>(towlower(c));
    return s;
}

#include "build/qol.inc"

static int g_fail = 0;
static void Check(bool ok, const char* what) {
    std::printf("  %s %s\n", ok ? "ok  " : "FAIL", what);
    if (!ok) ++g_fail;
}

using namespace SmartAudioCore;

// A small world: Spotify plays music; other apps start and stop; the island's commands change it.
struct World {
    Machine m;
    double t = 0.0;
    Mode mode = Mode::Duck;
    bool playing = true;
    float spotifyVol = 0.8f;
    std::map<std::wstring, float> others;  // app name -> peak
    std::wstring mic;
    std::vector<Output> log;

    Output Tick(double dt = 0.25) {
        t += dt;
        Input in;
        in.now = t;
        in.mode = mode;
        in.musicPlaying = playing;
        in.musicKey = L"c:\\spotify\\spotify.exe";
        in.musicVolume = spotifyVol;
        in.apps.push_back({in.musicKey, L"Spotify", playing ? 0.4f : 0.0f, false});
        for (auto& [name, peak] : others) in.apps.push_back({L"c:\\" + name + L".exe", name, peak, false});
        in.micApp = mic;
        Output out = m.Step(in);
        if (out.setVolume >= 0.0f) spotifyVol = out.setVolume;  // (the real thread fades over 0.8 s)
        if (out.pause) playing = false;
        if (out.resume) playing = true;
        log.push_back(out);
        return out;
    }
    void Run(double seconds) { for (double end = t + seconds; t < end - 1e-9;) Tick(); }
    int Count(Note n) const { int c = 0; for (const Output& o : log) c += o.note == n; return c; }
};

static void TestDuck() {
    std::puts("duck: a video over the music");
    World w;
    w.Run(1.0);
    w.others[L"Chrome"] = 0.3f;
    w.Run(1.0);
    Check(w.spotifyVol > 0.79f, "one second of sound doesn't count yet");
    w.Run(1.0);
    Check(std::fabs(w.spotifyVol - 0.16f) < 0.001f, "after 1.5 s the music goes to 20% of 80%");
    Check(w.Count(Note::SteppedAside) == 1, "one 'stepped aside' note");
    w.others[L"Chrome"] = 0.0f;
    w.Run(1.5);
    Check(w.spotifyVol < 0.2f, "still down 1.5 s after the video stops");
    w.Run(1.0);
    Check(std::fabs(w.spotifyVol - 0.8f) < 0.001f, "back to 80% after 2 s of quiet");
    Check(w.Count(Note::BackOther) == 1, "one 'is back' note");
}

static void TestShortPing() {
    std::puts("duck: a message ping doesn't count");
    World w;
    w.Run(1.0);
    w.others[L"Discord"] = 0.5f;
    w.Run(0.75);
    w.others[L"Discord"] = 0.0f;
    w.Run(3.0);
    Check(w.spotifyVol > 0.79f && w.Count(Note::SteppedAside) == 0, "music untouched");
}

static void TestUserOverride() {
    std::puts("duck: they turn the music up themselves");
    World w;
    w.others[L"Chrome"] = 0.3f;
    w.Run(2.0);
    Check(w.spotifyVol < 0.2f, "ducked");
    w.Run(1.0);
    w.spotifyVol = 0.6f;  // their own change
    w.Run(1.0);
    w.others[L"Chrome"] = 0.0f;
    w.Run(3.0);
    Check(std::fabs(w.spotifyVol - 0.6f) < 0.001f, "their volume stays (not put back to 80%)");
    w.others[L"Chrome"] = 0.3f;
    w.Run(2.0);
    Check(w.spotifyVol < 0.2f, "after a quiet spell a new sound steps it aside again");
}

static void TestMusicStops() {
    std::puts("duck: they pause the music while it's down");
    World w;
    w.others[L"Chrome"] = 0.3f;
    w.Run(2.0);
    w.Run(1.0);
    w.playing = false;
    w.Tick();
    Check(std::fabs(w.spotifyVol - 0.8f) < 0.001f, "volume put back at once, quietly");
    Check(w.Count(Note::BackOther) == 0, "no 'is back' note");
}

static void TestPauseMode() {
    std::puts("pause mode");
    World w;
    w.mode = Mode::Pause;
    w.others[L"Chrome"] = 0.3f;
    w.Run(2.0);
    Check(!w.playing, "paused");
    w.others[L"Chrome"] = 0.0f;
    w.Run(2.5);
    Check(w.playing, "plays again after 2 s of quiet");
    // They play it themselves while it's paused for a video: it isn't paused again for that video.
    World v;
    v.mode = Mode::Pause;
    v.others[L"Chrome"] = 0.3f;
    v.Run(2.0);
    v.Run(3.0);
    v.playing = true;
    v.Run(3.0);
    Check(v.playing, "their play stays");
}

static void TestIgnore() {
    std::puts("ignore list");
    World w;
    w.others[L"OBS Studio"] = 0.3f;
    Input in;
    w.Run(3.0);
    Check(w.spotifyVol < 0.2f, "without the list OBS ducks the music");
    World v;
    v.others[L"OBS Studio"] = 0.3f;
    for (int i = 0; i < 12; ++i) {
        v.t += 0.25;
        Input x;
        x.now = v.t;
        x.musicPlaying = true;
        x.musicKey = L"c:\\spotify\\spotify.exe";
        x.musicVolume = 0.8f;
        x.apps = {{x.musicKey, L"Spotify", 0.4f, false}, {L"c:\\obs64.exe", L"OBS Studio", 0.3f, false}};
        x.ignore = {L"obs"};
        if (v.m.Step(x).setVolume >= 0.0f) v.spotifyVol = 0.0f;
    }
    Check(v.spotifyVol > 0.79f, "with 'obs' in the list it doesn't");
}

static void TestCall() {
    std::puts("call");
    World w;
    w.Run(1.0);
    w.mic = L"Discord";
    w.Run(2.5);
    Check(w.playing && !w.m.InCall(), "the mic held 2.5 s isn't a call yet");
    const Output start = w.Tick(0.75);
    Check(start.callStarted && start.pause && w.m.InCall(), "3 s: a call; the music pauses");
    w.others[L"Discord"] = 0.5f;  // the call's own voices don't count
    w.Run(10.0);
    Check(!w.playing && w.m.PausedForCall(), "still paused during the call");
    w.mic.clear();
    w.others[L"Discord"] = 0.0f;
    w.Run(1.5);
    Check(w.m.InCall(), "1.5 s after the mic is let go, still a call");
    w.Run(1.0);
    Check(!w.m.InCall() && w.playing, "then it ends and the music plays again");
    Check(w.Count(Note::BackCall) == 1, "one 'the call ended' note");

    World v;  // the mic used by an app that isn't for calls
    v.mic = L"Audacity";
    v.Run(10.0);
    Check(!v.m.InCall() && v.playing, "a recording app isn't a call");

    World u;  // they play the music themselves during the call: it's theirs
    u.mic = L"Microsoft Teams";
    u.Run(4.0);
    Check(u.m.InCall() && !u.playing, "Teams call pauses the music");
    u.Run(3.0);
    u.playing = true;
    u.Run(1.0);
    u.mic.clear();
    u.Run(3.0);
    Check(!u.m.InCall() && u.Count(Note::BackCall) == 0, "no resume or note when they played it themselves");
}

static void TestOff() {
    std::puts("switched off part way");
    World w;
    w.others[L"Chrome"] = 0.3f;
    w.Run(3.0);
    Check(w.spotifyVol < 0.2f, "ducked");
    w.mode = Mode::Off;
    w.Tick();
    Check(std::fabs(w.spotifyVol - 0.8f) < 0.001f, "turned back up when switched off");
    w.Run(3.0);
    Check(std::fabs(w.spotifyVol - 0.8f) < 0.001f, "and left alone after");
}

static void TestCodes() {
    std::puts("one-time codes");
    Check(FindOneTimeCode(L"Your verification code is 482913") == L"482913", "plain code");
    Check(FindOneTimeCode(L"482913 is your Instagram code. Don't share it.") == L"482913", "code first");
    Check(FindOneTimeCode(L"Use OTP 7731 to log in") == L"7731", "4 digits");
    Check(FindOneTimeCode(L"G-552193 is your Google verification code") == L"552193", "Google's G- prefix: the digits (its box takes them)");
    Check(FindOneTimeCode(L"Rs 4,500.00 debited, ref 99812233") == L"", "no code words: nothing");
    Check(FindOneTimeCode(L"Your code: meeting at 10:45, room 1204") == L"1204", "times skipped");
    Check(FindOneTimeCode(L"Login alert: $1250 spent") == L"", "amounts skipped");
    Check(FindOneTimeCode(L"See you soon") == L"", "ordinary message");
}

static void TestNet() {
    std::puts("internet lost / back");
    using namespace NetWatchCore;
    Watch w;
    double t = 0;
    bool lost = false, back = false;
    for (; t < 30; t += 3) lost = lost || w.Step(t, false, 0) == Event::Lost;
    Check(!lost, "never online yet (starting up): nothing");
    w.Step(t, true, 0);
    t += 3;
    Check(w.Step(t, false, 0) == Event::None, "first offline reading: nothing yet");
    t += 3;
    Check(w.Step(t, false, 0) == Event::None, "second offline reading: nothing yet");
    t += 3;
    Check(w.Step(t, false, 0) == Event::None, "third offline reading (6 s after the first): nothing yet");
    t += 3;
    Check(w.Step(t, false, 0) == Event::Lost, "fourth reading (9 s after the first): lost");
    t += 3;
    Check(w.Step(t, false, 0) == Event::None, "said once");
    t += 30;
    back = w.Step(t, true, 0) == Event::Back;
    Check(back && w.lastOffline > 38 && w.lastOffline < 43, "back, offline ~42 s");
    Watch q;
    q.Step(0, true, 0);
    bool any = false;
    for (double u = 3; u < 15; u += 3) any = any || q.Step(u, false, 20.0) != Event::None;
    any = any || q.Step(15, true, 20.0) != Event::None;
    Check(!any, "a blip right after a wake: neither lost nor back");
    Check(Duration(42) == L"42 s" && Duration(185) == L"3 min" && Duration(3900) == L"1 h 5 min", "durations");
}

static void TestAway() {
    std::puts("away card grouping");
    using namespace AwayCore;
    std::vector<Notice> n = {
        {L"Mail", L"mail!App", L"University office"}, {L"WhatsApp", L"wa!App", L"Aarav"}, {L"WhatsApp", L"wa!App", L"Riya"},
        {L"WhatsApp", L"wa!App", L"Aarav"},           {L"WhatsApp", L"wa!App", L"Kabir"}, {L"WhatsApp", L"wa!App", L"Riya"},
        {L"Mail", L"mail!App", L"Library"},           {L"WhatsApp", L"wa!App", L"Isha"}};
    const std::vector<Group> g = GroupByApp(n);
    Check(g.size() == 2 && g[0].app == L"WhatsApp" && g[0].count == 6, "WhatsApp first with 6");
    Check(GroupTitle(g[0]) == L"WhatsApp \u00b7 6 messages", "chat title says messages");
    Check(GroupFrom(g[0]) == L"Aarav, Riya and 2 more", "who: two names and the rest counted (distinct)");
    Check(GroupTitle(g[1]) == L"Mail \u00b7 2 new", "other apps say new");
    Check(GroupFrom(g[1]) == L"University office and Library", "two names");
    Check(GroupTitle(GroupByApp({{L"Telegram", L"", L"Ana"}})[0]) == L"Telegram \u00b7 1 message", "one message");
}

int main() {
    TestAway();
    TestNet();
    TestDuck();
    TestShortPing();
    TestUserOverride();
    TestMusicStops();
    TestPauseMode();
    TestIgnore();
    TestCall();
    TestOff();
    TestCodes();
    std::printf(g_fail ? "%d FAILED\n" : "all passed\n", g_fail);
    return g_fail ? 1 : 0;
}
