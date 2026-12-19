// Animated mockups of the signature features, and recordings of them as built ("real-" names). The canvas, the
// drawing helpers and the recorder live in mockup_kit.inc.
//   build\mockups.exe <mod .wh.cpp> <out dir> [mockup ...]      (no names: all of them)
#include "mockup_kit.inc"

namespace {

// ---------------------------------------------------------------------------------------------------------------
// Capsule outline, walked by distance: the point at `dist` along it (from the top centre, clockwise).
struct Outline {
    D2D1_RECT_F r;
    float rad;
    float Length() const {
        const float straight = std::max(0.0f, (r.right - r.left) - 2 * rad);
        const float vert = std::max(0.0f, (r.bottom - r.top) - 2 * rad);
        return 2 * straight + 2 * vert + 2 * kPi * rad;
    }
    D2D1_POINT_2F At(float dist) const {
        const float L = Length();
        dist = std::fmod(std::fmod(dist, L) + L, L);
        const float sw = std::max(0.0f, (r.right - r.left) - 2 * rad), sh = std::max(0.0f, (r.bottom - r.top) - 2 * rad);
        const float cx = (r.left + r.right) * 0.5f;
        const float arc = kPi * 0.5f * rad;
        // top centre → right along the top
        if (dist < sw * 0.5f) return {cx + dist, r.top};
        dist -= sw * 0.5f;
        if (dist < arc) { const float a = -kPi * 0.5f + dist / rad; return {r.right - rad + rad * std::cos(a), r.top + rad + rad * std::sin(a)}; }
        dist -= arc;
        if (dist < sh) return {r.right, r.top + rad + dist};
        dist -= sh;
        if (dist < arc) { const float a = dist / rad; return {r.right - rad + rad * std::cos(a), r.bottom - rad + rad * std::sin(a)}; }
        dist -= arc;
        if (dist < sw) return {r.right - rad - dist, r.bottom};
        dist -= sw;
        if (dist < arc) { const float a = kPi * 0.5f + dist / rad; return {r.left + rad + rad * std::cos(a), r.bottom - rad + rad * std::sin(a)}; }
        dist -= arc;
        if (dist < sh) return {r.left, r.bottom - rad - dist};
        dist -= sh;
        if (dist < arc) { const float a = kPi + dist / rad; return {r.left + rad + rad * std::cos(a), r.top + rad + rad * std::sin(a)}; }
        dist -= arc;
        return {r.left + rad + dist, r.top};
    }
};

// A stroke along the outline from `from` to `to` (distances), as a polyline.
void OutlineStroke(const Draw& d, const Outline& o, float from, float to, D2D1_COLOR_F col, float width) {
    if (to <= from) return;
    ComPtr<ID2D1PathGeometry> g;
    d.c.factory->CreatePathGeometry(g.GetAddressOf());
    ComPtr<ID2D1GeometrySink> sink;
    g->Open(sink.GetAddressOf());
    const int n = std::max(2, int((to - from) / 3.0f));
    sink->BeginFigure(o.At(from), D2D1_FIGURE_BEGIN_HOLLOW);
    for (int i = 1; i <= n; ++i) sink->AddLine(o.At(from + (to - from) * i / n));
    sink->EndFigure(D2D1_FIGURE_END_OPEN);
    sink->Close();
    ComPtr<ID2D1StrokeStyle> style;
    D2D1_STROKE_STYLE_PROPERTIES sp = D2D1::StrokeStyleProperties(D2D1_CAP_STYLE_ROUND, D2D1_CAP_STYLE_ROUND, D2D1_CAP_STYLE_ROUND,
                                                                  D2D1_LINE_JOIN_ROUND);
    d.c.factory->CreateStrokeStyle(sp, nullptr, 0, style.GetAddressOf());
    d.rt->DrawGeometry(g.Get(), d.Brush(col).Get(), width, style.Get());
}

// A comet running along the outline: a bright head and a fading tail behind it.
void Comet(const Draw& d, const Outline& o, float head, D2D1_COLOR_F col, float tail, float alpha) {
    const int n = 36;
    for (int k = n; k >= 1; --k) {
        const float f = float(k) / n;
        const D2D1_POINT_2F p = o.At(head - tail * f);
        d.Circle(p, d.s * (2.6f - 1.6f * f), WithA(col, alpha * 0.75f * (1 - f) * (1 - f)));
    }
    const D2D1_POINT_2F p = o.At(head);
    d.Glow(p, 14.0f * d.s, WithA(col, 0.55f * alpha));
    d.Circle(p, 2.8f * d.s, WithA(D2D1::ColorF(1, 1, 1), alpha));
}

// The gooey bridge between two circles (the "metaball" shape), filled.
void Metaball(const Draw& d, D2D1_POINT_2F c1, float r1, D2D1_POINT_2F c2, float r2, D2D1_COLOR_F col,
              float v = 0.5f, float handle = 2.4f) {
    const float dx = c2.x - c1.x, dy = c2.y - c1.y, dist = std::sqrt(dx * dx + dy * dy);
    const float maxDist = r1 + r2 * 2.5f;
    if (r1 <= 0 || r2 <= 0 || dist > maxDist || dist <= std::fabs(r1 - r2)) return;
    float u1 = 0, u2 = 0;
    if (dist < r1 + r2) {
        u1 = std::acos(Clamp((r1 * r1 + dist * dist - r2 * r2) / (2 * r1 * dist), -1, 1));
        u2 = std::acos(Clamp((r2 * r2 + dist * dist - r1 * r1) / (2 * r2 * dist), -1, 1));
    }
    const float between = std::atan2(dy, dx);
    const float spread = std::acos(Clamp((r1 - r2) / dist, -1, 1));
    const float a1 = between + u1 + (spread - u1) * v, a2 = between - u1 - (spread - u1) * v;
    const float a3 = between + kPi - u2 - (kPi - u2 - spread) * v, a4 = between - kPi + u2 + (kPi - u2 - spread) * v;
    const auto vec = [](D2D1_POINT_2F c, float a, float r) { return D2D1::Point2F(c.x + r * std::cos(a), c.y + r * std::sin(a)); };
    const D2D1_POINT_2F p1 = vec(c1, a1, r1), p2 = vec(c1, a2, r1), p3 = vec(c2, a3, r2), p4 = vec(c2, a4, r2);
    const float pd = std::hypot(p1.x - p3.x, p1.y - p3.y);
    const float d2 = std::min(v * handle, pd / (r1 + r2)) * std::min(1.0f, dist * 2 / (r1 + r2));
    const float hr1 = r1 * d2, hr2 = r2 * d2;
    const D2D1_POINT_2F h1 = vec(p1, a1 - kPi / 2, hr1), h2 = vec(p2, a2 + kPi / 2, hr1);
    const D2D1_POINT_2F h3 = vec(p3, a3 + kPi / 2, hr2), h4 = vec(p4, a4 - kPi / 2, hr2);
    ComPtr<ID2D1PathGeometry> g;
    d.c.factory->CreatePathGeometry(g.GetAddressOf());
    ComPtr<ID2D1GeometrySink> sink;
    g->Open(sink.GetAddressOf());
    sink->BeginFigure(p1, D2D1_FIGURE_BEGIN_FILLED);
    sink->AddBezier(D2D1::BezierSegment(h1, h3, p3));
    sink->AddLine(p4);
    sink->AddBezier(D2D1::BezierSegment(h4, h2, p2));
    sink->EndFigure(D2D1_FIGURE_END_CLOSED);
    sink->Close();
    d.rt->FillGeometry(g.Get(), d.Brush(col).Get());
}

// The album accent, pushed brighter and more saturated: the "hero" colour.
D2D1_COLOR_F Vivid(D2D1_COLOR_F c, float hueShift = 0.0f, float sat = 0.85f, float val = 1.0f) {
    float h, s, v;
    ToHsv(c, &h, &s, &v);
    return Hsv(h + hueShift, std::max(s, sat), val);
}

// ---------------------------------------------------------------------------------------------------------------
// 1. Song Map + Jump to chorus.
struct Section {
    double a, b;
    const wchar_t* name;
    int kind;  // 0 intro/outro, 1 verse, 2 chorus, 3 bridge, 4 break
    const wchar_t* first;
};
const std::vector<Section>& Sections() {
    static const std::vector<Section> v = {
        {0, 8, L"Intro", 0, L""},
        {8, 21.5, L"Verse", 1, L"Streetlights hum a quiet tune"},
        {22, 35, L"Chorus", 2, L"Hold on, hold on to the afterglow"},
        {35, 39.5, L"Break", 4, L""},
        {40, 51.5, L"Verse", 1, L"Morning comes and takes it all away"},
        {52, 65, L"Chorus", 2, L"Hold on, hold on to the afterglow"},
        {65, 69.5, L"Break", 4, L""},
        {70, 81.5, L"Bridge", 3, L"And the city lights keep falling"},
        {82, 95, L"Chorus", 2, L"Hold on, hold on to the afterglow"},
        {95, 100, L"Outro", 0, L""},
    };
    return v;
}

Frame SongMapFrame(double t) {
    // 0.0-0.9 the map draws in, 1.0-2.6 the mouse hovers the bridge, 2.9-3.5 it moves to the chip,
    // 3.6 click: the playhead flies to the chorus, which then glows while it plays.
    const double clickAt = 3.6;
    const double jumpDur = 0.45;
    double pos;
    if (t < clickAt) pos = 41.0 + t;
    else if (t < clickAt + jumpDur) pos = Lerp(float(41.0 + clickAt), 52.0f, EaseOut(float((t - clickAt) / jumpDur)));
    else pos = 52.0 + (t - clickAt - jumpDur);
    Frame f;
    f.state = Song(pos * 1000.0);
    f.expanded = true;
    f.erase = [](Canvas& c, const Draw& d) {
        // Remove the island's own bar and times: copy a clean background row over the strip.
        const float y = d.pill.top + MediaLayout::kScrubberY * d.s;
        c.Heal(int(d.pill.left + 14 * d.s), int(d.pill.right - 14 * d.s), int(y - 9 * d.s), int(y + 9 * d.s));
    };
    f.paint = [t, pos, clickAt](Draw& d) {
        const float s = d.s;
        const float y = d.pill.top + MediaLayout::kScrubberY * s;
        const float left = d.pill.left + (MediaLayout::kScrubMargin + MediaLayout::kScrubBarLeftInset) * s;
        const float right = d.pill.right - (MediaLayout::kScrubMargin + MediaLayout::kScrubBarRightInset) * s;
        const auto X = [&](double sec) { return left + float(sec / (kSongMs / 1000.0)) * (right - left); };
        const D2D1_COLOR_F hero = Vivid(d.accent, 0, 0.8f, 1.0f);
        const D2D1_COLOR_F bridge = Vivid(d.accent, 150, 0.6f, 0.95f);
        const D2D1_COLOR_F white = D2D1::ColorF(1, 1, 1);

        // Times, as the island draws them.
        auto small = d.Font(11, DWRITE_FONT_WEIGHT_NORMAL, L"Segoe UI Variable Small");
        auto fmt = [](double sec) { wchar_t b[16]; swprintf_s(b, L"%d:%02d", int(sec) / 60, int(sec) % 60); return std::wstring(b); };
        d.Text(fmt(pos), D2D1::RectF(d.pill.left + 14 * s, y - 10 * s, left - 8 * s, y + 10 * s), small.Get(), WithA(white, 0.55f),
               DWRITE_TEXT_ALIGNMENT_TRAILING);
        d.Text(L"-" + fmt(kSongMs / 1000.0 - pos), D2D1::RectF(right + 8 * s, y - 10 * s, d.pill.right - 14 * s, y + 10 * s),
               small.Get(), WithA(white, 0.55f));

        // Which section the mouse is on (the bridge, while hovering).
        const float hoverIn = Ease(Span(float(t), 1.15f, 1.35f)) * (1 - Ease(Span(float(t), 2.6f, 2.8f)));
        const auto& secs = Sections();
        int playing = -1;
        for (size_t i = 0; i < secs.size(); ++i) if (pos >= secs[i].a && pos < secs[i].b + 0.5) playing = int(i);

        for (size_t i = 0; i < secs.size(); ++i) {
            const Section& sec = secs[i];
            const float appear = Ease(Span(float(t), 0.06f * i, 0.06f * i + 0.35f));
            if (appear <= 0) continue;
            D2D1_COLOR_F col = sec.kind == 2 ? hero : sec.kind == 3 ? bridge : sec.kind == 1 ? WithA(white, 0.34f)
                             : sec.kind == 4 ? WithA(white, 0.08f) : WithA(white, 0.16f);
            const bool played = pos >= sec.b;
            if (!played && int(i) != playing) col.a *= 0.62f;
            float half = 2.6f * s;
            if (sec.kind == 2) half = 3.2f * s;
            if (i == 7) half += 2.0f * s * hoverIn;  // the bridge grows under the mouse
            const float x0 = X(sec.a) + 1.2f * s, x1 = Lerp(X(sec.a) + 1.2f * s, X(sec.b) - 1.2f * s, appear);
            // The chorus that is playing breathes.
            if (int(i) == playing && sec.kind == 2 && t > clickAt + 0.45) {
                const float k = float(t - clickAt - 0.45);
                const float glow = 0.5f + 0.5f * std::sin(k * 2 * kPi * 0.9f);
                d.RoundRect(D2D1::RectF(x0 - 3 * s, y - half - 4 * s, x1 + 3 * s, y + half + 4 * s), half + 4 * s,
                            WithA(hero, (0.16f + 0.14f * glow) * std::min(1.0f, k * 3)));
            }
            d.RoundRect(D2D1::RectF(x0, y - half, x1, y + half), half, WithA(col, col.a * appear));
        }

        // Playhead.
        const float px = X(pos);
        d.Glow(D2D1::Point2F(px, y), 12 * s, WithA(white, 0.35f));
        d.Circle(D2D1::Point2F(px, y), 6.2f * s, white);

        // "→ Chorus 0:52" chip above the bar, right end.
        auto chipFont = d.Font(11.5f, DWRITE_FONT_WEIGHT_SEMI_BOLD, L"Segoe UI Variable Small");
        const std::wstring chip = t < clickAt + 0.3 ? L"→  Chorus 0:52" : L"→  Chorus 1:22";
        const float cw = d.TextWidth(chip, chipFont.Get()) + 20 * s;
        const float chipIn = Ease(Span(float(t), 0.55f, 0.85f));
        const float press = (t > clickAt - 0.08 && t < clickAt + 0.12) ? 0.93f : 1.0f;
        const D2D1_RECT_F chipR = D2D1::RectF(right - cw, y - 34 * s, right, y - 14 * s);
        const float ccx = (chipR.left + chipR.right) / 2, ccy = (chipR.top + chipR.bottom) / 2;
        d.rt->SetTransform(D2D1::Matrix3x2F::Scale(press * (0.9f + 0.1f * chipIn), press * (0.9f + 0.1f * chipIn), D2D1::Point2F(ccx, ccy)));
        const float chipHover = Ease(Span(float(t), 3.25f, 3.4f));
        d.RoundRect(chipR, 10 * s, WithA(hero, (0.20f + 0.25f * chipHover) * chipIn));
        d.RoundRectStroke(chipR, 10 * s, WithA(hero, 0.55f * chipIn), 1.0f * s);
        d.Text(chip, chipR, chipFont.Get(), WithA(white, 0.95f * chipIn), DWRITE_TEXT_ALIGNMENT_CENTER);
        d.rt->SetTransform(D2D1::Matrix3x2F::Identity());

        // Hover label over the bridge.
        if (hoverIn > 0.01f) {
            const Section& b = secs[7];
            auto lf = d.Font(11, DWRITE_FONT_WEIGHT_SEMI_BOLD, L"Segoe UI Variable Small");
            auto lt = d.Font(11, DWRITE_FONT_WEIGHT_NORMAL, L"Segoe UI Variable Small");
            const std::wstring head = std::wstring(b.name) + L" · 1:10";
            const std::wstring body = L"“" + std::wstring(b.first) + L"”";
            const float tw = std::max(d.TextWidth(head, lf.Get()), d.TextWidth(body, lt.Get())) + 22 * s;
            const float cx = (X(b.a) + X(b.b)) / 2;
            const float lift = (1 - hoverIn) * 6 * s;
            D2D1_RECT_F tip = D2D1::RectF(cx - tw / 2, y - 62 * s + lift, cx + tw / 2, y - 18 * s + lift);
            if (tip.left < d.pill.left + 10 * s) { const float dx = d.pill.left + 10 * s - tip.left; tip.left += dx, tip.right += dx; }
            d.RoundRect(tip, 10 * s, D2D1::ColorF(0.13f, 0.13f, 0.15f, 0.96f * hoverIn));
            d.RoundRectStroke(tip, 10 * s, WithA(bridge, 0.6f * hoverIn), 1.0f * s);
            d.Text(head, D2D1::RectF(tip.left + 11 * s, tip.top + 4 * s, tip.right, tip.top + 22 * s), lf.Get(), WithA(bridge, hoverIn));
            d.Text(body, D2D1::RectF(tip.left + 11 * s, tip.top + 21 * s, tip.right, tip.bottom - 4 * s), lt.Get(),
                   WithA(white, 0.85f * hoverIn));
        }

        // The mouse: in from below, onto the bridge, then onto the chip and click.
        if (t > 0.7) {
            D2D1_POINT_2F a = D2D1::Point2F(X(60), y + 60 * s), b = D2D1::Point2F(X(75.5), y + 1 * s),
                          c = D2D1::Point2F(right - cw * 0.45f, y - 24 * s), e = D2D1::Point2F(right - cw * 0.3f, y + 30 * s);
            D2D1_POINT_2F p;
            if (t < 1.2) { const float k = EaseOut(Span(float(t), 0.7f, 1.2f)); p = {Lerp(a.x, b.x, k), Lerp(a.y, b.y, k)}; }
            else if (t < 2.75) p = b;
            else if (t < 3.3) { const float k = Ease(Span(float(t), 2.75f, 3.3f)); p = {Lerp(b.x, c.x, k), Lerp(b.y, c.y, k)}; }
            else if (t < 4.4) p = c;
            else { const float k = Ease(Span(float(t), 4.4f, 5.2f)); p = {Lerp(c.x, e.x, k), Lerp(c.y, e.y, k)}; }
            d.Cursor(p, t > clickAt - 0.08 && t < clickAt + 0.12);
        }
    };
    return f;
}

// ---------------------------------------------------------------------------------------------------------------
// 2. The island takes a breath before the chorus, and blooms on its first word.
Frame BreathFrame(double t) {
    const double chorus = 22.0;           // song seconds
    const double pos = 19.6 + t;          // GIF starts 2.4 s before the chorus
    const float before = float(chorus - pos);  // > 0 while waiting
    float k = 1.0f, level = 0.85f, kh = 1.0f;
    if (before > 0 && before < 1.5f) {
        const float in = Ease(1.0f - before / 1.5f);
        k = 1.0f - 0.04f * in;
        kh = 1.0f - 0.03f * in;
        level = Lerp(0.85f, 0.18f, in);
    } else if (before <= 0) {
        const float a = -before;  // seconds since the chorus started
        const float wob = std::exp(-a / 0.28f);
        k = 1.0f + wob * (-0.04f * std::cos(a * 2 * kPi * 1.5f) + 0.11f * std::sin(a * 2 * kPi * 1.5f));
        kh = 1.0f + wob * (-0.03f * std::cos(a * 2 * kPi * 1.5f) + 0.07f * std::sin(a * 2 * kPi * 1.5f));
        level = a < 0.6f ? 1.0f : 0.92f;
    }
    Frame f;
    f.state = Song(pos * 1000.0, false, level);
    f.lyricsPill = true;
    f.scaleW = k;
    f.scaleH = kh;
    f.paint = [before](Draw& d) {
        if (before > 0) return;
        const float a = -before;
        const D2D1_COLOR_F hero = Vivid(d.accent, 0, 0.8f, 1.0f);
        // Two rings leave the island, the second a beat behind.
        for (int i = 0; i < 2; ++i) {
            const float u = (a - i * 0.14f) / 0.85f;
            if (u <= 0 || u >= 1) continue;
            const float grow = EaseOut(u) * 34.0f * d.s * (i ? 0.8f : 1.0f);
            const float alpha = (1 - u) * (1 - u) * (i ? 0.45f : 0.85f);
            const D2D1_RECT_F r = D2D1::RectF(d.pill.left - grow, d.pill.top - grow * 0.55f, d.pill.right + grow, d.pill.bottom + grow * 0.55f);
            const float rad = d.radius + grow * 0.55f;
            d.RoundRectStroke(r, rad, WithA(hero, alpha * 0.35f), (7.0f - 5.0f * u) * d.s * 2.2f);
            d.RoundRectStroke(r, rad, WithA(hero, alpha), (3.2f - 2.4f * u) * d.s);
        }
    };
    return f;
}

// ---------------------------------------------------------------------------------------------------------------
// 3. Lyrics that perform: words weigh what the singer puts into them, held notes stretch, ad-libs float away.
struct PWord {
    std::wstring text;
    double at;      // song seconds
    float loud;     // 0..1, how hard it is sung
    double hold;    // seconds the last vowel is held (0 = none)
};
struct PLine {
    double at, end;
    std::vector<PWord> words;
    std::wstring adlib;
    double adlibAt;
};
const std::vector<PLine>& PerformLines() {
    static const std::vector<PLine> v = {
        {25.2, 28.3, {{L"Don't", 25.2, 0.35f, 0}, {L"let", 25.5, 0.3f, 0}, {L"the", 25.7, 0.25f, 0}, {L"morning", 25.9, 0.55f, 0},
                      {L"take", 26.6, 0.5f, 0}, {L"it", 26.9, 0.3f, 0}, {L"slow", 27.1, 0.6f, 0.9}}, L"", 0},
        {28.4, 31.5, {{L"I'm", 28.4, 0.45f, 0}, {L"NEVER", 28.75, 1.0f, 0}, {L"going", 29.35, 0.5f, 0}, {L"back", 29.8, 0.8f, 0}},
         L"(no, no)", 30.35},
        {31.6, 35.0, {{L"Hold", 31.6, 0.7f, 0}, {L"on,", 31.9, 0.55f, 0}, {L"hold", 32.2, 0.75f, 0}, {L"on", 32.5, 0.6f, 0},
                      {L"to", 32.75, 0.3f, 0}, {L"the", 32.9, 0.3f, 0}, {L"afterglow", 33.1, 0.9f, 1.3}}, L"", 0},
    };
    return v;
}

// A text layout whose words carry their own weight (Segoe UI Variable's weight axis, 300-700).
ComPtr<IDWriteTextLayout> WeightedLine(const Draw& d, const PLine& line, double pos, float px, std::vector<DWRITE_TEXT_RANGE>* ranges,
                                       bool* axisOk) {
    std::wstring text;
    ranges->clear();
    for (size_t i = 0; i < line.words.size(); ++i) {
        if (i) text += L' ';
        ranges->push_back({UINT32(text.size()), UINT32(line.words[i].text.size())});
        text += line.words[i].text;
    }
    auto fmt = d.Font(px, DWRITE_FONT_WEIGHT_NORMAL, L"Segoe UI Variable Display");
    ComPtr<IDWriteTextLayout> layout;
    d.c.dw->CreateTextLayout(text.c_str(), UINT32(text.size()), fmt.Get(), 4000, 100, layout.GetAddressOf());
    ComPtr<IDWriteTextLayout4> l4;
    *axisOk = SUCCEEDED(layout.As(&l4)) && l4;
    ComPtr<IDWriteTextLayout1> l1;
    layout.As(&l1);
    for (size_t i = 0; i < line.words.size(); ++i) {
        const PWord& w = line.words[i];
        const float sung = Ease(float((pos - w.at) / 0.16));  // the weight comes in as the word is sung
        const float weight = Lerp(360.0f, 360.0f + 340.0f * w.loud, sung);
        if (l4) {
            DWRITE_FONT_AXIS_VALUE ax = {DWRITE_FONT_AXIS_TAG_WEIGHT, weight};
            l4->SetFontAxisValues(&ax, 1, (*ranges)[i]);
        } else {
            layout->SetFontWeight(DWRITE_FONT_WEIGHT(int(weight / 100) * 100), (*ranges)[i]);
        }
    }
    return layout;
}

Frame PerformFrame(double t) {
    const double pos = 26.6 + t;
    Frame f;
    // The island draws its pill with invisible lyrics; this mockup writes the line itself.
    f.state = Song(pos * 1000.0, true, 0.8f);
    f.lyricsPill = true;
    f.paint = [pos](Draw& d) {
        const float s = d.s;
        const float h = d.pill.bottom - d.pill.top;
        const float textLeft = d.pill.left + (6.0f + 10.0f) * s + (h - 12.0f * s);
        const float textRight = d.pill.right - 52.0f * s;
        const float cy = (d.pill.top + d.pill.bottom) * 0.5f;
        const D2D1_COLOR_F hero = Vivid(d.accent, 0, 0.55f, 1.0f);
        const auto& lines = PerformLines();
        // The line on screen, sliding up as the next one comes in.
        for (size_t li = 0; li < lines.size(); ++li) {
            const PLine& L = lines[li];
            const double next = li + 1 < lines.size() ? lines[li + 1].at : 1e9;
            const float in = Ease(float((pos - (L.at - 0.25)) / 0.3));
            const float out = Ease(float((pos - (next - 0.25)) / 0.3));
            const float vis = in * (1 - out);
            if (vis <= 0.01f) continue;
            const float dy = (1 - in) * 14 * s - out * 14 * s;
            std::vector<DWRITE_TEXT_RANGE> ranges;
            bool axisOk = false;
            ComPtr<IDWriteTextLayout> layout = WeightedLine(d, L, pos, 13.5f, &ranges, &axisOk);
            // A held note: that word is drawn on its own, stretching wider for as long as the note lasts.
            int heldWord = -1;
            float stretch = 1.0f;
            for (size_t i = 0; i < L.words.size(); ++i) {
                const PWord& w = L.words[i];
                if (w.hold > 0 && pos > w.at) {
                    heldWord = int(i);
                    const float held = Clamp(float((pos - w.at - 0.1) / w.hold), 0.0f, 1.0f);
                    const float after = float(pos - w.at - 0.1 - w.hold);
                    stretch = 1.0f + 0.22f * Ease(held) - (after > 0 ? 0.22f * EaseOut(Clamp(after / 0.35f, 0, 1)) : 0.0f);
                }
            }
            ComPtr<ID2D1SolidColorBrush> clear = d.Brush(D2D1::ColorF(0, 0, 0, 0));
            if (heldWord >= 0) layout->SetDrawingEffect(clear.Get(), ranges[size_t(heldWord)]);
            DWRITE_TEXT_METRICS m = {};
            layout->GetMetrics(&m);
            const float x = textLeft;
            const float y = cy - m.height / 2 + dy;
            d.rt->PushAxisAlignedClip(D2D1::RectF(textLeft - 2 * s, d.pill.top, textRight, d.pill.bottom), D2D1_ANTIALIAS_MODE_PER_PRIMITIVE);
            // Unsung words dim, sung ones bright; the word being sung glows in the accent.
            auto dim = d.Brush(D2D1::ColorF(1, 1, 1, 0.38f * vis));
            d.rt->DrawTextLayout(D2D1::Point2F(x, y), layout.Get(), dim.Get(), D2D1_DRAW_TEXT_OPTIONS_CLIP);
            // Sung part: draw again, clipped to the sung words.
            float litRight = x;
            int current = -1;
            for (size_t i = 0; i < L.words.size(); ++i) {
                if (pos < L.words[i].at) break;
                current = int(i);
                DWRITE_HIT_TEST_METRICS hm[4];
                UINT32 count = 0;
                layout->HitTestTextRange(ranges[i].startPosition, ranges[i].length, x, y, hm, 4, &count);
                for (UINT32 k = 0; k < count; ++k) litRight = std::max(litRight, hm[k].left + hm[k].width);
            }
            if (current >= 0) {
                d.rt->PushAxisAlignedClip(D2D1::RectF(x - 4 * s, d.pill.top, litRight + 1 * s, d.pill.bottom), D2D1_ANTIALIAS_MODE_PER_PRIMITIVE);
                const PWord& w = L.words[size_t(current)];
                const float fresh = 1 - Clamp(float((pos - w.at) / 0.5), 0.0f, 1.0f);
                if (w.loud > 0.75f && fresh > 0) {
                    // A loud word throws a little light around itself.
                    DWRITE_HIT_TEST_METRICS hm[4];
                    UINT32 count = 0;
                    layout->HitTestTextRange(ranges[size_t(current)].startPosition, ranges[size_t(current)].length, x, y, hm, 4, &count);
                    if (count) d.Glow(D2D1::Point2F(hm[0].left + hm[0].width / 2, hm[0].top + hm[0].height / 2), hm[0].width * 0.75f,
                                      WithA(hero, 0.45f * fresh * vis));
                }
                auto lit = d.Brush(D2D1::ColorF(1, 1, 1, vis));
                d.rt->DrawTextLayout(D2D1::Point2F(x, y), layout.Get(), lit.Get(), D2D1_DRAW_TEXT_OPTIONS_CLIP);
                d.rt->PopAxisAlignedClip();
            }
            if (heldWord >= 0) {
                // The held word, stretched from its left edge, with a soft light that grows with the note.
                const PWord& w = L.words[size_t(heldWord)];
                PLine solo{L.at, L.end, {w}, L"", 0};
                std::vector<DWRITE_TEXT_RANGE> r2;
                bool ok2 = false;
                ComPtr<IDWriteTextLayout> wl = WeightedLine(d, solo, pos, 13.5f, &r2, &ok2);
                DWRITE_HIT_TEST_METRICS hm[4];
                UINT32 count = 0;
                layout->HitTestTextRange(ranges[size_t(heldWord)].startPosition, ranges[size_t(heldWord)].length, x, y, hm, 4, &count);
                if (count) {
                    DWRITE_TEXT_METRICS wm = {};
                    wl->GetMetrics(&wm);
                    const float wx = hm[0].left, wy = y;
                    d.Glow(D2D1::Point2F(wx + wm.width * stretch * 0.55f, cy), wm.width * 0.7f * stretch,
                           WithA(hero, 0.35f * (stretch - 1.0f) / 0.22f * vis));
                    d.rt->SetTransform(D2D1::Matrix3x2F::Scale(stretch, 1.0f, D2D1::Point2F(wx, cy)));
                    d.rt->DrawTextLayout(D2D1::Point2F(wx, wy), wl.Get(), d.Brush(D2D1::ColorF(1, 1, 1, vis)).Get());
                    d.rt->SetTransform(D2D1::Matrix3x2F::Identity());
                }
            }
            d.rt->PopAxisAlignedClip();

            // The ad-lib: it sits at the end of the line, then peels off and drifts up out of the island as smoke.
            if (!L.adlib.empty() && pos > L.adlibAt - 0.4) {
                const float u = float(pos - L.adlibAt);
                auto af = d.Font(11.5f, DWRITE_FONT_WEIGHT_SEMI_LIGHT, L"Segoe UI Variable Display", DWRITE_FONT_STYLE_ITALIC);
                const float aw = d.TextWidth(L.adlib, af.Get());
                const float startX = x + m.width + 8 * s, startY = cy;
                const float appear = Ease(Span(u, -0.4f, -0.1f));
                for (int ghost = 3; ghost >= 0; --ghost) {
                    const float g = std::max(0.0f, u - ghost * 0.07f);
                    const float rise = EaseOut(Clamp(g / 1.3f, 0, 1));
                    // The island hangs from the top of the screen, so the ad-lib drifts down and away below it.
                    const float px = startX + rise * 64 * s, py = startY + rise * 44 * s;
                    float alpha = appear * (1 - Ease(Clamp((g - 0.5f) / 0.9f, 0, 1)));
                    if (ghost) alpha *= 0.22f / ghost;
                    if (alpha < 0.01f) continue;
                    const float sc = 1 + rise * 0.25f;
                    d.rt->SetTransform(D2D1::Matrix3x2F::Rotation(7 * rise, D2D1::Point2F(px, py)) *
                                       D2D1::Matrix3x2F::Scale(sc, sc, D2D1::Point2F(px, py)));
                    d.Text(L.adlib, D2D1::RectF(px, py - 12 * s, px + aw + 4 * s, py + 12 * s), af.Get(),
                           u > 0 ? Mix(WithA(D2D1::ColorF(1, 1, 1), alpha), WithA(hero, alpha), rise) : D2D1::ColorF(1, 1, 1, 0.45f * alpha));
                    d.rt->SetTransform(D2D1::Matrix3x2F::Identity());
                }
            }
            static bool told = false;
            if (!told) { wprintf(L"weight axis through IDWriteTextLayout4: %ls\n", axisOk ? L"yes" : L"no (named weights)"); told = true; }
        }
    };
    return f;
}

// ---------------------------------------------------------------------------------------------------------------
// 4. Beat-locked: the same 124 BPM song, today's pulse vs one that keeps time through the quiet bars.
float Kick(double t, bool quietBars) {
    const double beat = 60.0 / 124.0;
    const double ph = std::fmod(t, beat) / beat;
    const int bar = int(t / (beat * 4));
    const bool quiet = quietBars && (bar == 2 || bar == 3);
    const float hit = float(std::exp(-ph * 7.0));
    return quiet ? 0.22f + 0.05f * float(std::sin(t * 13.0)) : 0.32f + 0.68f * hit;
}
Frame BeatFrame(double t, bool locked) {
    Frame f;
    const double beat = 60.0 / 124.0;
    const double ph = std::fmod(t, beat) / beat;
    // Today: the rim follows the level, so the quiet bars go flat. Beat-locked: the level the rim sees is the
    // predicted beat, softer in the quiet bars but never lost.
    float level = Kick(t, true);
    if (locked) {
        const int bar = int(t / (beat * 4));
        const bool quiet = bar == 2 || bar == 3;
        level = (quiet ? 0.35f : 0.32f) + (quiet ? 0.45f : 0.68f) * float(std::exp(-ph * 7.0));
    }
    f.state = PlainSong((30.0 + t) * 1000.0, level);
    f.state.media.title = L"Paper Lanterns";
    f.paint = [t, locked, ph](Draw& d) {
        if (!locked) return;
        // The beat-locked pill also breathes a hair on each beat.
        (void)t;
        (void)ph;
        (void)d;
    };
    if (locked) {
        const float pump = float(std::exp(-ph * 6.0));
        f.scaleW = 1.0f + 0.012f * pump;
        f.scaleH = 1.0f + 0.03f * pump;
    }
    return f;
}

// ---------------------------------------------------------------------------------------------------------------
// 5. Liquid island: a download splits off as its own droplet and merges back; then the edge light language.
Frame LiquidFrame(double t) {
    Frame f;
    f.state = PlainSong((30.0 + t) * 1000.0, 0.7f);
    // Merge-back wobble on the pill itself.
    const double mergeAt = 5.0;
    if (t > mergeAt) {
        const float a = float(t - mergeAt);
        const float wob = std::exp(-a / 0.22f);
        f.scaleW = 1.0f + 0.05f * wob * std::sin(a * 2 * kPi * 2.2f);
        f.scaleH = 1.0f - 0.04f * wob * std::sin(a * 2 * kPi * 2.2f);
    }
    f.paint = [t, mergeAt](Draw& d) {
        const float s = d.s;
        const float h = d.pill.bottom - d.pill.top;
        const float r1 = h * 0.5f;
        const D2D1_POINT_2F cap = D2D1::Point2F(d.pill.right - r1, (d.pill.top + d.pill.bottom) * 0.5f);
        // The droplet is made of the same stuff as the island: its colour where the right end is, and its rim.
        const D2D1_COLOR_F body = d.c.At(int(d.pill.right - 9 * s), int(cap.y + h * 0.18f));
        const D2D1_COLOR_F fill = D2D1::ColorF(body.r, body.g, body.b, 1.0f);
        const D2D1_COLOR_F blue = D2D1::ColorF(0.04f, 0.52f, 1.0f);

        // The droplet: out (1.0-1.7 s), downloading (to 4.4 s), back in (4.4-5.0 s).
        const float r2 = h * 0.42f;
        const float away = r1 + r2 * 2.5f + 6 * s;  // past the snapping distance
        float dist = -1;
        if (t >= 1.0 && t < 1.7) dist = Lerp(r1 - r2, away, EaseOut(float((t - 1.0) / 0.7)));
        else if (t >= 1.7 && t < 4.4) dist = away;
        else if (t >= 4.4 && t < mergeAt) dist = Lerp(away, r1 - r2 * 0.6f, Ease(float((t - 4.4) / (mergeAt - 4.4))));
        if (dist >= 0) {
            float rr = r2;
            if (t >= 1.7 && t < 2.6) rr *= 1.0f + 0.10f * std::exp(-(float(t) - 1.7f) / 0.15f) * std::sin((float(t) - 1.7f) * 2 * kPi * 3.0f);
            if (t < 1.25) rr *= Ease(float((t - 1.0) / 0.25)) * 0.6f + 0.4f;
            const D2D1_POINT_2F c2 = D2D1::Point2F(cap.x + dist, cap.y);
            // Soft shadow under the droplet, like the island's own.
            d.Glow(D2D1::Point2F(c2.x, c2.y + 4 * s), rr * 1.5f, D2D1::ColorF(0, 0, 0, 0.35f));
            Metaball(d, cap, r1, c2, rr, fill);
            d.Circle(c2, rr, fill);
            if (dist > r1 + rr) d.Ring(c2, rr - 0.6f * s, 1.2f * s, WithA(d.accent, 0.55f));
            // The download inside it.
            const float dl = Clamp(float((t - 1.8) / 2.5), 0.0f, 1.0f);
            const float show = Ease(Span(float(t), 1.6f, 1.85f)) * (1 - Ease(Span(float(t), 4.45f, 4.7f)));
            if (show > 0.01f) {
                const float rr2 = rr * 0.66f;
                d.Ring(c2, rr2, 2.6f * s, D2D1::ColorF(1, 1, 1, 0.16f * show));
                if (dl > 0) {
                    ComPtr<ID2D1PathGeometry> g;
                    d.c.factory->CreatePathGeometry(g.GetAddressOf());
                    ComPtr<ID2D1GeometrySink> sk;
                    g->Open(sk.GetAddressOf());
                    const float a0 = -kPi / 2, a1 = a0 + 2 * kPi * std::min(dl, 0.9999f);
                    sk->BeginFigure(D2D1::Point2F(c2.x + rr2 * std::cos(a0), c2.y + rr2 * std::sin(a0)), D2D1_FIGURE_BEGIN_HOLLOW);
                    sk->AddArc(D2D1::ArcSegment(D2D1::Point2F(c2.x + rr2 * std::cos(a1), c2.y + rr2 * std::sin(a1)), D2D1::SizeF(rr2, rr2),
                                                0, D2D1_SWEEP_DIRECTION_CLOCKWISE, dl > 0.5f ? D2D1_ARC_SIZE_LARGE : D2D1_ARC_SIZE_SMALL));
                    sk->EndFigure(D2D1_FIGURE_END_OPEN);
                    sk->Close();
                    ComPtr<ID2D1StrokeStyle> round;
                    d.c.factory->CreateStrokeStyle(D2D1::StrokeStyleProperties(D2D1_CAP_STYLE_ROUND, D2D1_CAP_STYLE_ROUND), nullptr, 0,
                                                   round.GetAddressOf());
                    d.rt->DrawGeometry(g.Get(), d.Brush(dl >= 1 ? D2D1::ColorF(0.2f, 0.84f, 0.35f, show) : WithA(blue, show)).Get(),
                                       2.6f * s, round.Get());
                }
                // Arrow, or a tick when done.
                auto br = d.Brush(D2D1::ColorF(1, 1, 1, 0.92f * show));
                if (dl < 1) {
                    d.rt->DrawLine(D2D1::Point2F(c2.x, c2.y - 6 * s), D2D1::Point2F(c2.x, c2.y + 5 * s), br.Get(), 1.8f * s);
                    d.rt->DrawLine(D2D1::Point2F(c2.x - 4 * s, c2.y + 1 * s), D2D1::Point2F(c2.x, c2.y + 5 * s), br.Get(), 1.8f * s);
                    d.rt->DrawLine(D2D1::Point2F(c2.x + 4 * s, c2.y + 1 * s), D2D1::Point2F(c2.x, c2.y + 5 * s), br.Get(), 1.8f * s);
                } else {
                    d.rt->DrawLine(D2D1::Point2F(c2.x - 5 * s, c2.y), D2D1::Point2F(c2.x - 1.5f * s, c2.y + 4 * s), br.Get(), 2.0f * s);
                    d.rt->DrawLine(D2D1::Point2F(c2.x - 1.5f * s, c2.y + 4 * s), D2D1::Point2F(c2.x + 5.5f * s, c2.y - 4 * s), br.Get(), 2.0f * s);
                }
            }
        }

        // The edge light language. 6.0-7.3 s: a comet runs round once ("something arrived").
        // 7.6-9.8 s: the charger goes in: a green bolt laps the edge, then the level fills to 78 % and fades.
        const Outline o{D2D1::RectF(d.pill.left + 0.8f * s, d.pill.top + 0.8f * s, d.pill.right - 0.8f * s, d.pill.bottom - 0.8f * s),
                        d.radius - 0.8f * s};
        const float L = o.Length();
        if (t > 6.0 && t < 7.4) {
            const float u = float((t - 6.0) / 1.3);
            const float alpha = Ease(Span(u, 0, 0.12f)) * (1 - Ease(Span(u, 0.85f, 1.0f)));
            Comet(d, o, L * EaseOut(u) * 1.05f, Vivid(d.accent, 0, 0.35f, 1.0f), L * 0.28f, alpha);
        }
        const D2D1_COLOR_F green = D2D1::ColorF(0.19f, 0.82f, 0.35f);
        if (t > 7.6 && t < 8.05) {
            const float u = float((t - 7.6) / 0.45);
            Comet(d, o, L * u, green, L * 0.35f, 1 - Ease(Span(u, 0.8f, 1.0f)));
        }
        if (t > 8.0 && t < 10.2) {
            const float fill = EaseOut(Span(float(t), 8.0f, 8.9f)) * 0.78f;
            const float alpha = 1 - Ease(Span(float(t), 9.6f, 10.2f));
            OutlineStroke(d, o, 0, L * fill, WithA(green, 0.28f * alpha), 7.5f * s);
            OutlineStroke(d, o, 0, L * fill, WithA(green, alpha), 2.4f * s);
            d.Circle(o.At(L * fill), 2.6f * s, WithA(D2D1::ColorF(1, 1, 1), alpha));
        }
    };
    return f;
}

// ---------------------------------------------------------------------------------------------------------------
// The same five, built: drawn by the mod's real code, with nothing painted on top but the mouse pointer. The scenes
// only script what the island would see and hear live: the song position, the mouse, a download, the singer's
// loudness (the vocal meter's output) and the tempo (the beat clock's output).
std::wstring Lower(std::wstring s) {
    for (wchar_t& c : s) c = wchar_t(towlower(c));
    return s;
}

// The song with word timing on the lines the performing scene sings (as LRCLIB's word-synced lyrics have).
SharedState SongWithWords(double posMs) {
    SharedState st = Song(posMs);
    std::vector<LyricsLine> v = st.lyrics.lines.vec();
    for (const PLine& p : PerformLines()) {
        for (LyricsLine& l : v) {
            if (l.timeMs != int64_t(std::llround(p.at * 1000))) continue;
            const std::wstring low = Lower(l.text);
            size_t from = 0;
            for (const PWord& w : p.words) {
                const size_t at = low.find(Lower(w.text), from);
                if (at == std::wstring::npos) continue;
                l.words.push_back(LyricsWord{uint32_t(at), int64_t(std::llround(w.at * 1000))});
                from = at + w.text.size();
            }
            const size_t open = l.text.find(L'(');
            if (!p.adlib.empty() && open != std::wstring::npos) {
                l.words.push_back(LyricsWord{uint32_t(open), int64_t(std::llround(p.adlibAt * 1000))});
            }
        }
    }
    st.lyrics.lines = LyricsLines(std::move(v));
    return st;
}

// How loud the singer is at song second `pos` (what the vocal meter reads): each word's loudness while it is
// sung, held through a long note, near silence between lines.
float SungLoudness(double pos) {
    for (const PLine& p : PerformLines()) {
        for (size_t i = 0; i < p.words.size(); ++i) {
            const PWord& w = p.words[i];
            const double end = i + 1 < p.words.size() ? p.words[i + 1].at : w.at + 0.35 + w.hold;
            if (pos >= w.at && pos < end) return w.loud * (0.92f + 0.08f * float(std::sin(pos * 31.0)));
        }
    }
    return 0.04f;
}

Frame RealSongMapFrame(double t) {
    const double clickAt = 3.6;
    // The button jumps to 0:51.75, a moment before the chorus's first word.
    const double pos = t < clickAt ? 41.0 + t : 51.75 + (t - clickAt);
    Frame f;
    f.state = Song(pos * 1000.0);
    f.expanded = true;
    f.before = [t, clickAt](double, double at) {
        g_songMapHoverFrac = (t > 1.15 && t < 2.75) ? 0.755f : -1.0f;  // over the bridge
        g_chorusChipHover = t > 3.25 && t < 3.75;
        if (t >= clickAt) {
            g_chorusJumpFrom = float((41.0 + clickAt) / (kSongMs / 1000.0));
            g_chorusJumpAt = at - (t - clickAt);
        } else {
            g_chorusJumpAt = -1.0;
        }
    };
    f.paint = [t, clickAt](Draw& d) {
        const float s = d.s;
        const float y = d.pill.top + MediaLayout::kScrubberY * s;
        const float left = d.pill.left + (MediaLayout::kScrubMargin + MediaLayout::kScrubBarLeftInset) * s;
        const float right = d.pill.right - (MediaLayout::kScrubMargin + MediaLayout::kScrubBarRightInset) * s;
        const auto X = [&](double sec) { return left + float(sec / (kSongMs / 1000.0)) * (right - left); };
        const D2D1_POINT_2F chip = D2D1::Point2F(d.pill.left + (g_chorusChipL + g_chorusChipR) * 0.5f * s,
                                                 d.pill.top + (g_chorusChipT + g_chorusChipB) * 0.5f * s);
        if (t > 0.7) {
            const D2D1_POINT_2F a = D2D1::Point2F(X(60), y + 60 * s), b = D2D1::Point2F(X(75.5), y + 1 * s),
                                c = chip, e = D2D1::Point2F(chip.x + 10 * s, y + 30 * s);
            D2D1_POINT_2F p;
            if (t < 1.2) { const float k = EaseOut(Span(float(t), 0.7f, 1.2f)); p = {Lerp(a.x, b.x, k), Lerp(a.y, b.y, k)}; }
            else if (t < 2.75) p = b;
            else if (t < 3.3) { const float k = Ease(Span(float(t), 2.75f, 3.3f)); p = {Lerp(b.x, c.x, k), Lerp(b.y, c.y, k)}; }
            else if (t < 4.4) p = c;
            else { const float k = Ease(Span(float(t), 4.4f, 5.2f)); p = {Lerp(c.x, e.x, k), Lerp(c.y, e.y, k)}; }
            d.Cursor(p, t > clickAt - 0.08 && t < clickAt + 0.12);
        }
    };
    return f;
}

Frame RealBreathFrame(double t) {
    Frame f;
    f.state = Song((19.6 + t) * 1000.0);
    f.lyricsPill = true;
    return f;
}

Frame RealPerformFrame(double t) {
    const double pos = 26.6 + t;
    Frame f;
    f.state = SongWithWords(pos * 1000.0);
    f.lyricsPill = true;
    f.before = [pos](double, double at) {
        g_vocalLevel = SungLoudness(pos);
        g_vocalAt = at;
    };
    return f;
}

Frame RealBeatFrame(double t, bool locked) {
    Frame f;
    f.state = PlainSong((30.0 + t) * 1000.0, Kick(t, true));
    f.state.media.title = L"Paper Lanterns";
    f.before = [t, locked](double, double at) {
        g_beatPeriod = locked ? 60.0 / 124.0 : 0.0;  // what the beat clock reports for this song
        g_beatAnchor = at - t;
    };
    return f;
}

Frame RealLiquidFrame(double t) {
    Frame f;
    f.state = PlainSong((30.0 + t) * 1000.0, 0.7f);
    if (t >= 1.0 && t < 4.4) {
        TrafficCollect::Item it;
        it.progress = Clamp(float((t - 1.8) / 2.5), 0.0f, 1.0f);
        it.upload = false;
        f.state.traffic.items.push_back(it);
    }
    if (t >= 6.0 && t < 9.0) {  // a photo arrives from the phone
        f.state.drop.active = true;
        f.state.drop.mode = DropMode::Received;
        f.state.drop.title = L"IMG_2041.jpg";
    }
    f.before = [t](double, double at) {
        g_chargeInLevel = 0.78f;
        g_chargeInAt = t >= 7.6 ? at - (t - 7.6) : -1.0;  // the charger goes in at 7.6 s
    };
    return f;
}

// ---------------------------------------------------------------------------------------------------------------
// Stress: the lines that broke live (long lines, a word belted in capitals near the pill's end, held notes in the
// middle of a line, ad-libs at the end, a chant), sung as the vocal meter would read them.
const std::vector<PLine>& StressLines() {
    const auto line = [](double at, std::vector<std::pair<std::wstring, float>> words, double dur, std::wstring adlib,
                         std::vector<std::pair<int, double>> holds = {}) {
        PLine p{at, at + dur, {}, adlib, 0};
        double t = at;
        for (size_t i = 0; i < words.size(); ++i) {
            double hold = 0;
            for (auto& h : holds) if (h.first == int(i)) hold = h.second;
            p.words.push_back(PWord{words[i].first, t, words[i].second, hold});
            t += 0.34 + hold;
        }
        p.adlibAt = t + 0.1;
        return p;
    };
    static const std::vector<PLine> v = {
        line(2.0, {{L"Midnight", 0.5f}, {L"walks", 0.45f}, {L"us", 0.3f}, {L"past", 0.5f}, {L"the", 0.4f}, {L"Cinemas", 0.85f}}, 3.4,
             L"(Cinemas)", {{5, 0.4}}),
        line(5.6, {{L"Ring", 1.0f}, {L"down", 0.4f}, {L"the", 0.3f}, {L"farewell,", 0.7f}, {L"Cinemas", 0.8f}}, 3.4,
             L"(ring down the farewell)"),
        line(9.2, {{L"So", 0.4f}, {L"we", 0.35f}, {L"wait,", 0.6f}, {L"won't", 1.0f}, {L"you", 0.4f}, {L"say", 0.5f},
                   {L"together", 0.55f}, {L"or", 0.35f}, {L"we", 0.35f}, {L"fall?", 0.7f}}, 4.2, L""),
        line(13.6, {{L"So,", 0.5f}, {L"quiet", 0.6f}, {L"harbour,", 0.9f}, {L"while", 0.4f}, {L"we", 0.35f}, {L"count", 0.5f},
                    {L"the", 0.5f}}, 4.2, L"", {{2, 1.4}}),
        line(18.0, {{L"Rain", 0.5f}, {L"is", 0.3f}, {L"beatin'", 0.5f}, {L"time,", 0.55f}, {L"the", 0.3f}, {L"window", 0.55f},
                    {L"is", 0.35f}, {L"shining", 1.0f}}, 4.2, L"", {{7, 1.3}}),
        line(22.4, {{L"Oh-oh-oh-oh-oh,", 0.9f}, {L"oh-oh-oh-oh-oh", 1.0f}}, 3.0, L"(yeah)"),
    };
    return v;
}

float SungLoudnessIn(const std::vector<PLine>& lines, double pos) {
    for (const PLine& p : lines) {
        for (size_t i = 0; i < p.words.size(); ++i) {
            const PWord& w = p.words[i];
            const double end = i + 1 < p.words.size() ? p.words[i + 1].at : w.at + 0.35 + w.hold;
            if (pos >= w.at && pos < end) return w.loud * (0.92f + 0.08f * float(std::sin(pos * 31.0)));
        }
    }
    return 0.04f;
}

SharedState StressSong(double posMs) {
    SharedState st = Song(posMs);
    std::vector<LyricsLine> v;
    for (const PLine& p : StressLines()) {
        LyricsLine l;
        l.timeMs = int64_t(std::llround(p.at * 1000));
        for (size_t i = 0; i < p.words.size(); ++i) {
            if (i) l.text += L' ';
            l.words.push_back(LyricsWord{uint32_t(l.text.size()), int64_t(std::llround(p.words[i].at * 1000))});
            l.text += p.words[i].text;
        }
        if (!p.adlib.empty()) {
            l.text += L' ';
            l.words.push_back(LyricsWord{uint32_t(l.text.size()), int64_t(std::llround(p.adlibAt * 1000))});
            l.text += p.adlib;
        }
        v.push_back(l);
    }
    LyricsLine end;
    end.timeMs = 26000;
    v.push_back(end);
    st.lyrics.lines = LyricsLines(std::move(v));
    st.media.title = L"Stress Test";
    st.lyrics.matchedTitle = st.media.title;
    return st;
}

Frame RealStressFrame(double t) {
    const double pos = 1.4 + t;
    Frame f;
    f.state = StressSong(pos * 1000.0);
    f.lyricsPill = true;
    f.before = [pos](double, double at) {
        g_chargeInAt = -1.0;  // no charger from an earlier scene
        g_vocalLevel = SungLoudnessIn(StressLines(), pos);
        g_vocalAt = at;
    };
    return f;
}

// A browser download while music plays: only the taskbar progress knows about it (no tracked transfer).
int g_liquidChecks = 0;
Frame RealLiquidTaskbarFrame(double t) {
    Frame f;
    f.state = PlainSong((30.0 + t) * 1000.0, 0.7f);
    if (t >= 0.8 && t < 4.6) {
        f.state.progress.active = true;
        f.state.progress.percent = int(Clamp(float((t - 1.2) / 3.0), 0.0f, 1.0f) * 100.0f);
        // The island must keep the music pill (the droplet carries the download), not switch to the Progress pill.
        const auto kinds = ChooseActivities(f.state, GetSettingsCopy(), NowSeconds());
        if (kinds.empty() || kinds[0] != IslandKind::Media) {
            fwprintf(stderr, L"FAIL: a download while music plays took the island over (kind %d)\n", kinds.empty() ? -1 : int(kinds[0]));
            ++g_liquidChecks;
        }
    }
    return f;
}

// ---------------------------------------------------------------------------------------------------------------
// The sweep: every song in the island's own lyrics cache, played through the real pill frame by frame, with each
// frame checked. Writes <out>\sweep.txt (and a picture of the first frame of each problem).
//   build\mockups.exe <mod> <out dir> sweep [lyrics dir]
struct LyricSweepProbe {
    struct Word { int64_t start, end; float loud; };

    static float Hash01(uint64_t x) {
        x ^= x >> 33; x *= 0xff51afd7ed558ccdULL; x ^= x >> 33; x *= 0xc4ceb9fe1a85ec53ULL; x ^= x >> 33;
        return float(x % 100000) / 100000.0f;
    }

    static int Run(Renderer& r, Canvas& cv, const std::wstring& lyricsDir, const std::wstring& outDir) {
        const std::filesystem::path out = std::filesystem::path(outDir) / L"sweep";
        std::error_code ec;
        std::filesystem::remove_all(out, ec);
        std::filesystem::create_directories(out);
        FILE* log = _wfopen((out / L"sweep.txt").c_str(), L"w, ccs=UTF-8");
        const Settings s = GetSettingsCopy();
        std::map<std::string, int> counts;
        int songs = 0, frames = 0, pics = 0, songsWithIssues = 0;
        double now = NowSeconds();
        const auto t0 = GetTickCount64();
        for (const auto& fe : std::filesystem::directory_iterator(lyricsDir)) {
            if (fe.path().extension() != L".lrc") continue;
            std::ifstream f(fe.path(), std::ios::binary);
            const std::string data((std::istreambuf_iterator<char>(f)), std::istreambuf_iterator<char>());
            LyricsCache::Entry e;
            if (!LyricsCache::ParseEntry(data, &e) || !e.synced || e.lines.size() < 4) continue;
            std::wstring title, artist;
            {
                std::istringstream hs(data);
                std::string l;
                while (std::getline(hs, l) && l != "---") {
                    if (!l.empty() && l.back() == '\r') l.pop_back();
                    if (l.rfind("title=", 0) == 0) title = Widen(l.substr(6));
                    if (l.rfind("artist=", 0) == 0) artist = Widen(l.substr(7));
                }
            }
            // SWEEP_ONLY=<part of the title> runs one song; SWEEP_TRACE=<from s>,<to s> logs each frame there.
            if (const wchar_t* only = _wgetenv(L"SWEEP_ONLY"); only && *only) {  // titles, split by '|'
                bool hit = false;
                for (std::wstring rest = only; !rest.empty() && !hit;) {
                    const size_t bar = rest.find(L'|');
                    const std::wstring part = rest.substr(0, bar);
                    hit = !part.empty() && title.find(part) != std::wstring::npos;
                    rest = bar == std::wstring::npos ? L"" : rest.substr(bar + 1);
                }
                if (!hit) continue;
            }
            double traceFrom = -1, traceTo = -1;
            if (const wchar_t* tr = _wgetenv(L"SWEEP_TRACE"); tr && *tr) swscanf_s(tr, L"%lf,%lf", &traceFrom, &traceTo);
            ++songs;
            int64_t lastMs = 0;
            for (const LyricsLine& l : e.lines) lastMs = std::max(lastMs, l.timeMs);
            const int64_t durMs = std::max<int64_t>(int64_t(e.durationSec) * 1000, lastMs + 6000);
            // How hard each word is "sung": the long held ones loud, a few belted, the rest moderate.
            std::vector<Word> words;
            for (size_t i = 0; i < e.lines.size(); ++i) {
                const LyricsLine& l = e.lines[i];
                const int64_t lineEnd = l.endMs > 0 ? l.endMs : (i + 1 < e.lines.size() ? e.lines[i + 1].timeMs : l.timeMs + 4000);
                if (l.words.empty()) {
                    words.push_back({l.timeMs, lineEnd, 0.4f + 0.3f * Hash01(i * 977)});
                    continue;
                }
                for (size_t k = 0; k < l.words.size(); ++k) {
                    const int64_t st = l.words[k].startMs;
                    int64_t en = k + 1 < l.words.size() ? l.words[k + 1].startMs : lineEnd;
                    en = std::min(en, st + 2500);
                    const float u = Hash01(i * 131 + k * 7 + 1);
                    float loud = 0.35f + 0.4f * u;
                    if (en - st >= 650) loud = 0.95f;
                    else if (u > 0.93f) loud = 0.98f;
                    words.push_back({st, en, loud});
                }
            }
            SharedState st = Song(0);
            st.media.title = title.empty() ? fe.path().stem().wstring() : title;
            st.media.artist = artist;
            st.media.endTicks = durMs * 10000;
            st.media.clock.durationMs = double(durMs);
            st.lyrics.lines = LyricsLines(std::vector<LyricsLine>(e.lines));
            st.lyrics.matchedTitle = st.media.title;
            st.lyrics.matchedArtist = artist;
            Activity a = ActivityForKind(IslandKind::Media, s, st);
            a.width = kCollapsedLyricsWidth * s.sizeScale;

            std::wstring curText;
            double lineSince = 0.0;
            int badRun = 0, prevShout = -1;
            bool lineReported[4] = {};
            int songIssues = 0;
            const auto report = [&](const char* kind, double posS, const std::wstring& detail) {
                ++counts[kind];
                ++songIssues;
                fwprintf(log, L"%ls — %ls | %d:%04.1f | %hs | %ls\n", st.media.artist.c_str(), st.media.title.c_str(),
                         int(posS) / 60, std::fmod(posS, 60.0), kind, detail.c_str());
                if (pics < 120 && cv.CopyFrom(r)) {
                    wchar_t file[64];
                    swprintf_s(file, L"%03d-%hs.png", pics++, kind);
                    cv.Save((out / file).wstring());
                }
            };
            const double from = std::max<int64_t>(0, e.lines.front().timeMs - 1000) / 1000.0;
            const double to = std::min<int64_t>(durMs, lastMs + 5000) / 1000.0;
            for (double pos = from; pos < to; pos += 1.0 / 30.0) {
                now += 1.0 / 30.0;
                const int64_t posMs = int64_t(pos * 1000.0);
                st.media.clock.anchorMs = double(posMs);
                st.media.positionTicks = posMs * 10000;
                float level = 0.04f;
                for (const Word& w : words) {
                    if (posMs >= w.start && posMs < w.end) { level = w.loud * (0.92f + 0.08f * float(std::sin(pos * 31.0))); break; }
                }
                g_vocalLevel = level;
                g_vocalAt = now;
                g_chargeInAt = -1.0;
                r.Render(st, s, a, std::nullopt, a.width, a.height, 0.0f, false, false, now);
                ++frames;

                const CollapsedLyricLine& c = r.collapsedLyricCur_;
                if (pos >= traceFrom && pos <= traceTo && c.layout) {
                    DWRITE_TEXT_METRICS tm{};
                    c.layout->GetMetrics(&tm);
                    int lit = 0;
                    for (double la : c.litAt) lit += la >= 0.0 ? 1 : 0;
                    fwprintf(log, L"  %.2f perf=%d w=%.1f live=%.1f area=%.1f..%.1f x=%.1f pan=%.1f lit=%d/%zu shout=%d | %ls\n", pos, int(c.performing),
                             c.width, tm.widthIncludingTrailingWhitespace, r.lastLyricArea_.left, r.lastLyricArea_.right, c.x, r.pillPan_, lit,
                             c.words.size(), c.shoutWord, c.text.c_str());
                }
                if (!c.performing || !c.layout) continue;
                if (c.text != curText) {
                    curText = c.text;
                    lineSince = now;
                    badRun = 0;
                    prevShout = c.shoutWord;
                    std::fill(std::begin(lineReported), std::end(lineReported), false);
                }
                const D2D1_RECT_F area = r.lastLyricArea_;
                DWRITE_TEXT_METRICS tm{};
                if (FAILED(c.layout->GetMetrics(&tm))) continue;
                const float liveW = tm.widthIncludingTrailingWhitespace;
                // Capitals: they must land while the word is being sung, not after.
                // (A word with no small letters, like "DJ", "I", "1999" or Japanese, looks the same either way.)
                bool caseless = true;
                if (c.shoutWord >= 0 && size_t(c.shoutWord) < c.words.size()) {
                    const DWRITE_TEXT_RANGE wr = c.words[size_t(c.shoutWord)];
                    for (UINT32 q = wr.startPosition; q < wr.startPosition + wr.length && q < c.source.size(); ++q) {
                        if (iswlower(c.source[q])) caseless = false;
                    }
                }
                if (c.shoutWord >= 0 && prevShout < 0 && !caseless && size_t(c.shoutWord) < c.litAt.size()) {
                    const double lag = now - c.litAt[size_t(c.shoutWord)];
                    if (c.litAt[size_t(c.shoutWord)] >= 0.0 && lag > 0.16) {
                        report("late-capitals", pos, c.text + L"  (" + std::to_wstring(int(lag * 1000)) + L" ms after the word started)");
                    }
                }
                prevShout = c.shoutWord;
                if (now - lineSince < 0.4) continue;  // the line is still arriving
                if (liveW > c.limitW + 3.0f && !lineReported[0]) {
                    lineReported[0] = true;
                    report("too-wide", pos, c.text + L"  (" + std::to_wstring(int(liveW)) + L" > " + std::to_wstring(int(c.limitW)) + L")");
                }
                if (tm.height > (area.bottom - area.top) + 3.0f && !lineReported[1]) {
                    lineReported[1] = true;
                    report("too-tall", pos, c.text);
                }
                // The word being sung must be readable: inside the pill, clear of the faded ends.
                int cur = -1;
                for (size_t i = 0; i < c.litAt.size() && i < c.words.size(); ++i) {
                    if (c.litAt[i] >= 0.0) cur = int(i);
                }
                if (cur >= 0) {
                    DWRITE_HIT_TEST_METRICS hm[4];
                    UINT32 n = 0;
                    if (SUCCEEDED(c.layout->HitTestTextRange(c.words[size_t(cur)].startPosition, c.words[size_t(cur)].length, 0, 0, hm, 4, &n)) && n) {
                        const float wl = c.x + hm[0].left, wr = c.x + hm[n - 1].left + hm[n - 1].width;
                        const bool cutL = c.x < area.left - 0.5f, cutR = c.x + liveW > area.right + 0.5f;
                        const bool fits = hm[n - 1].left + hm[n - 1].width - hm[0].left <= (area.right - area.left) - 16.0f;
                        const bool bad = fits && (wl < area.left - 1.0f || wr > area.right + 1.0f || (cutL && wl < area.left + 6.0f && !(r.pillPanAtRest_ && wl >= area.left + 1.0f)) ||
                                         (cutR && wr > area.right - 6.0f));
                        badRun = bad ? badRun + 1 : 0;
                        if (badRun >= 8 && !lineReported[2]) {
                            lineReported[2] = true;
                            report("sung-word-cut", pos, c.text + L"  [" + c.text.substr(c.words[size_t(cur)].startPosition, c.words[size_t(cur)].length) + L"]");
                        }
                    }
                }
            }
            if (songIssues) ++songsWithIssues;
        }
        fwprintf(log, L"\n%d songs, %d frames, %d songs with a problem, %llu s\n", songs, frames, songsWithIssues,
                 (unsigned long long)((GetTickCount64() - t0) / 1000));
        for (const auto& [k, n] : counts) fwprintf(log, L"  %hs: %d\n", k.c_str(), n);
        fclose(log);
        wprintf(L"sweep: %d songs, %d frames, %d songs with a problem\n", songs, frames, songsWithIssues);
        for (const auto& [k, n] : counts) wprintf(L"  %hs: %d\n", k.c_str(), n);
        return 0;
    }
};

}  // namespace

int wmain(int argc, wchar_t** argv) {
    if (argc < 3) {
        fwprintf(stderr, L"usage: mockups <mod.wh.cpp> <out dir> [mockup ...]\n");
        return 2;
    }
    SetProcessDpiAwarenessContext(DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2);
    g_hostDir = argv[2];
    CreateDirectoryW(g_hostDir.c_str(), nullptr);
    LoadDefaults(argv[1]);
    g_hostSettings[L"Appearance.SizeScale"] = L"1.5";
    g_hostSettings[L"Appearance.AutoDpiScale"] = L"false";
    g_hostSettings[L"Modules.Lyrics"] = L"true";
    g_hostValues[L"CollapsedLyrics"] = 1;  // lyrics in the pill (a right-click toggle, kept as a value)
    CoInitializeEx(nullptr, COINIT_APARTMENTTHREADED);
    LoadSettings();

    Renderer r;
    Canvas c;
    if (!r.Initialize(nullptr) || !c.Init()) {
        fwprintf(stderr, L"the renderer didn't start\n");
        return 1;
    }
    if (argc >= 4 && std::wstring(argv[3]) == L"sweep") {
        g_hostSettings[L"Modules.KaraokeLyrics"] = L"true";
        LoadSettings();
        return LyricSweepProbe::Run(r, c, argc >= 5 ? argv[4] : L"C:/ProgramData/Windhawk/Engine/ModsWritable/mod-storage/local@dynamic-island-for-windows-fork/lyrics", g_hostDir);
    }
    std::set<std::wstring> wanted(argv + 3, argv + argc);
    const auto want = [&](const wchar_t* name) { return wanted.empty() || wanted.count(name) > 0; };
    Recorder rec{r, c, g_hostDir};
    if (want(L"song-map")) rec.Record(L"song-map", 6.4, SongMapFrame);
    if (want(L"chorus-breath")) rec.Record(L"chorus-breath", 4.2, BreathFrame);
    if (want(L"performing-lyrics")) rec.Record(L"performing-lyrics", 8.0, PerformFrame);
    if (want(L"beat")) {
        rec.Record(L"beat-today", 7.8, [](double t) { return BeatFrame(t, false); });
        rec.Record(L"beat-locked", 7.8, [](double t) { return BeatFrame(t, true); });
    }
    if (want(L"liquid")) rec.Record(L"liquid", 10.4, LiquidFrame);
    // The built features, from the mod's own code.
    g_hostSettings[L"Modules.Transfers"] = L"true";
    g_hostSettings[L"Modules.KaraokeLyrics"] = L"true";
    LoadSettings();
    if (want(L"real-song-map")) rec.Record(L"real-song-map", 6.4, RealSongMapFrame);
    if (want(L"real-chorus-breath")) rec.Record(L"real-chorus-breath", 4.2, RealBreathFrame);
    if (want(L"real-performing-lyrics")) rec.Record(L"real-performing-lyrics", 8.0, RealPerformFrame);
    if (want(L"real-liquid")) rec.Record(L"real-liquid", 10.4, RealLiquidFrame);
    if (want(L"real-stress")) rec.Record(L"real-stress", 24.0, RealStressFrame);
    if (want(L"real-liquid-taskbar")) rec.Record(L"real-liquid-taskbar", 7.0, RealLiquidTaskbarFrame);
    if (want(L"real-beat")) {
        g_hostSettings[L"Modules.BeatLocked"] = L"false";
        LoadSettings();
        rec.Record(L"real-beat-today", 7.8, [](double t) { return RealBeatFrame(t, false); });
        g_hostSettings[L"Modules.BeatLocked"] = L"true";
        LoadSettings();
        rec.Record(L"real-beat-locked", 7.8, [](double t) { return RealBeatFrame(t, true); });
    }
    return rec.failed || g_liquidChecks ? 1 : 0;
}
