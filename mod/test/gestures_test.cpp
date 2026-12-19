// Tests the mod's touchpad gestures, built on their own. gestures.mjs extracts "==Gestures begin/end==" into
// build/gestures.inc. Prints "ok …" / "FAIL …" per check; exits non-zero on a failure.
#include <algorithm>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <utility>
#include <vector>

#include "build/gestures.inc"

static int g_fail = 0;
static void Check(bool ok, const char* what) {
    std::printf("  %s %s\n", ok ? "ok  " : "FAIL", what);
    if (!ok) ++g_fail;
}

using namespace GestureCore;

// ── Two fingers ──
static void TestWheel() {
    std::puts("two-finger swipes");
    {
        Wheel w;
        double t = 10;
        int skips = 0;
        for (int i = 0; i < 20; ++i, t += 0.01) skips += w.Sideways(t, 30);
        for (int d = 28; d > 0; --d, t += 0.016) skips += w.Sideways(t, d);  // momentum
        Check(skips == 1, "one swipe and its momentum skip one song");
        t += 0.5;
        for (int i = 0; i < 12; ++i, t += 0.01) skips += w.Sideways(t, 30);
        Check(skips == 2, "a second swipe after a pause skips again");
        t += 0.6;
        int back = 0;
        for (int i = 0; i < 12; ++i, t += 0.01) back += w.Sideways(t, -30);
        Check(back == -1, "the other way is the previous song");
    }
    {
        Wheel w;
        double t = 10;
        int skips = 0, let = 0;
        for (int i = 0; i < 40; ++i, t += 0.01) {
            let += w.Upright(t, -30);
            skips += w.Sideways(t, i % 2 ? 12 : 9);
        }
        Check(skips == 0, "scrolling the pages a bit crooked never skips");
        Check(let == 40, "... and still turns the pages");
    }
    {
        Wheel w;
        double t = 10;
        int skips = 0, let = 0;
        for (int i = 0; i < 20; ++i, t += 0.01) {
            skips += w.Sideways(t, 30);
            let += w.Upright(t, 6);
        }
        Check(skips == 1, "a swipe a bit crooked skips");
        Check(let <= 2, "... and turns no page");
    }
    {
        Wheel w;
        double t = 10;
        int skips = 0;
        for (int i = 0; i < 12; ++i, t += 0.01) skips += w.Sideways(t, 30);
        t += 0.2;
        for (int i = 0; i < 12; ++i, t += 0.03) skips += w.Sideways(t, -30);
        Check(skips == 0, "right back the other way: next, then previous");
    }
    {
        Wheel w;
        int skips = 0;
        for (int i = 0; i < 5; ++i) skips += w.Sideways(10 + i * 2.0, 60);
        Check(skips == 0, "small nudges with long pauses add up to nothing");
    }
}

// ── One finger on the edge ──
struct Pad {
    Edge e;
    double t = 100;
    float level = 0.5f;
    bool onIsland = true;
    bool began = false, ended = false;
    int side = 0;
    Edge::Out Put(std::vector<Finger> down) {
        t += 0.007;
        Edge::Out o = e.Frame(t, down, onIsland, 1.58f, [&](int) { return level; });
        if (o.began) began = true, side = o.side;
        if (o.moved) level = o.level;
        if (o.ended) ended = true;
        return o;
    }
    void Line(float x0, float y0, float x1, float y1, int steps = 60) {
        for (int i = 0; i <= steps; ++i) Put({{0, x0 + (x1 - x0) * i / steps, y0 + (y1 - y0) * i / steps}});
    }
    void Lift() { Put({}); }
    Pad() { e.Listen(t); t += 1.0; }
};

static void TestEdge() {
    std::puts("edge slides");
    {
        Pad p;
        p.Line(0.95f, 0.6f, 0.95f, 0.25f);
        Check(p.began && p.side == 2, "up along the right edge: volume");
        Check(p.level > 0.92f && p.level < 1.0f, "35% of the pad's height is about half the range");
        p.Lift();
        Check(p.ended && p.e.Where() == Edge::State::Idle, "lifting ends it");
    }
    {
        Pad p;
        p.Line(0.04f, 0.3f, 0.06f, 0.5f);
        Check(p.began && p.side == 1 && p.level < 0.3f, "down along the left edge: brightness, less");
    }
    {
        Pad p;
        p.Line(0.95f, 0.9f, 0.95f, 0.1f);
        Check(p.level == 1.0f, "stops at 100%");
        p.Line(0.95f, 0.1f, 0.95f, 0.17f, 10);
        Check(p.level < 0.92f, "... and turns round at once");
    }
    {
        Pad p;
        p.Line(0.5f, 0.6f, 0.5f, 0.2f);
        Check(!p.began, "the middle of the pad does nothing");
        p.Line(0.5f, 0.2f, 0.97f, 0.2f);
        p.Line(0.97f, 0.2f, 0.97f, 0.8f);
        Check(!p.began, "nor does a finger that wanders to the edge");
    }
    {
        Pad p;
        p.Line(0.95f, 0.5f, 0.6f, 0.45f);
        Check(!p.began && p.e.Where() == Edge::State::Ignored, "from the edge inwards it moves the pointer");
    }
    {
        Pad p;
        p.onIsland = false;
        p.Line(0.95f, 0.6f, 0.95f, 0.2f);
        Check(!p.began, "the pointer isn't on the island: nothing");
    }
    {
        Pad p;
        p.Line(0.95f, 0.6f, 0.95f, 0.5f);
        const float at = p.level;
        p.Put({{0, 0.95f, 0.5f}, {1, 0.4f, 0.5f}});
        Check(p.ended, "a second finger ends it");
        p.Line(0.95f, 0.5f, 0.95f, 0.2f);
        Check(p.level == at, "... until every finger is up");
    }
    {
        Pad p;
        p.level = -1.0f;
        p.Line(0.05f, 0.6f, 0.05f, 0.2f);
        Check(!p.began, "no screen to dim: nothing");
    }
    {
        Edge e;  // listening starts while the finger that brought the pointer here is still down, at the edge
        double t = 5;
        e.Listen(t);
        bool began = false;
        for (int i = 0; i < 60; ++i) {
            t += 0.007;
            began |= e.Frame(t, {{0, 0.96f, 0.8f - i * 0.01f}}, true, 1.58f, [](int) { return 0.5f; }).began;
        }
        Check(!began, "the finger that brought the pointer onto the island doesn't count");
    }
    {
        Pad p;
        p.Line(0.95f, 0.5f, 0.952f, 0.49f, 100);
        Check(!p.began && p.e.Where() == Edge::State::Waiting, "a finger at rest on the edge waits");
    }
}

// ── Reports spread over several (as this pad sends them: "n 2 id 0", "n 0 id 1") ──
static void TestContacts() {
    std::puts("touchpad reports");
    Contacts c;
    std::vector<Finger> down;
    Check(c.Add(1, {{{0, 0.6f, 0.4f}, true}}, &down) && down.size() == 1, "one finger: one report");
    Check(!c.Add(2, {{{0, 0.6f, 0.4f}, true}}, &down), "two fingers: the first report waits");
    Check(c.Add(0, {{{1, 0.7f, 0.2f}, true}}, &down) && down.size() == 2, "... the second completes it");
    c.Add(2, {{{0, 0.6f, 0.4f}, false}}, &down);
    Check(c.Add(0, {{{1, 0.7f, 0.2f}, true}}, &down) && down.size() == 1 && down[0].id == 1, "one of them lifted");
    Check(c.Add(1, {{{0, 0.6f, 0.4f}, false}}, &down) && down.empty(), "the last one lifted");
    Check(c.Add(2, {{{0, 0.1f, 0.1f}, true}, {{1, 0.2f, 0.2f}, true}, {{0, 0, 0}, false}}, &down) && down.size() == 2, "all fingers in one report");
    Check(!c.Add(0, {{{1, 0.7f, 0.2f}, true}}, &down), "a stray report means nothing");
}

int main() {
    TestWheel();
    TestEdge();
    TestContacts();
    std::printf(g_fail ? "%d FAILED\n" : "all passed\n", g_fail);
    return g_fail != 0;
}
