// Mockups of the island 1.5 round (quality of life, the volume mixer, Quick settings and the three new ideas),
// for approval before anything is built. The mod's real renderer draws the island every frame; only what doesn't
// exist yet is painted on top, at the island's own scale, fonts and colours. Sizes and motion come from the mod's
// own numbers (its size spring, its pill heights). Frames go to build\qol\<name>; mockup_gif.py makes the GIFs.
//   build\qol_mockups.exe <mod .wh.cpp> <out dir> [scene ...]
#include "mockup_kit.inc"

namespace {

std::wstring g_fixtureDir;

// Multiplies a colour's alpha (WithA replaces it, which would turn the faint fills solid).
D2D1_COLOR_F Fade(D2D1_COLOR_F c, float a) { c.a *= a; return c; }

// ── helpers ─────────────────────────────────────────────────────────────────────────────────────────────────────
// The island's own size spring (the window loop's numbers: 380/26 growing, 200/28 shrinking), driven through a list
// of (time, target) keys, so a mockup grows and shrinks exactly as the island would.
struct Track {
    std::vector<std::pair<double, float>> keys;
    float At(double t) const {
        SpringValue v;
        v.Reset(keys.front().second);
        size_t i = 1;
        double now = 0.0;
        while (now < t) {
            while (i < keys.size() && keys[i].first <= now) v.target = keys[i++].second;
            const double step = std::min(1.0 / 240.0, t - now);
            const bool grow = v.target > v.value;
            v.Step(float(step), grow ? 380.0f : 200.0f, grow ? 26.0f : 28.0f);
            now += step;
        }
        return v.value;
    }
};

// Fills the island's inside with its own colour, row by row (left and right edge colours blended across the row),
// so it keeps its gradient, tint and rim; new content is painted over it. Only columns [x0, x1) and rows [y0, y1).
void ClearInside(Canvas& c, D2D1_RECT_F pill, float radius, float x0 = -1e9f, float x1 = 1e9f, float y0 = -1e9f,
                 float y1 = 1e9f) {
    (void)radius;
    GdiFlush();
    // The island draws itself a little off the asked size at times (it squashes on a lyric change), so each row's
    // edges are found in the pixels: the first and last opaque pixel inside the pill's box.
    const int top = int(std::max(pill.top + 2.0f, y0)), bottom = int(std::min(pill.bottom - 2.0f, y1));
    const int bl = std::max(0, int(pill.left) - 30), br = std::min(c.w - 1, int(pill.right) + 30);
    for (int y = std::max(top, 0); y < std::min(bottom, c.h); ++y) {
        const uint8_t* row = c.bits + size_t(y) * c.w * 4;
        // "Opaque" is relative: the island can be see-through (Transparency), so the body's alpha is the row's
        // typical alpha, not 255.
        int el = -1, er = -1;
        std::vector<uint8_t> alphas;
        for (int x = bl; x <= br; ++x) if (row[x * 4 + 3] > 20) alphas.push_back(row[x * 4 + 3]);
        if (alphas.size() < 24) continue;
        std::nth_element(alphas.begin(), alphas.begin() + alphas.size() / 2, alphas.end());
        const int solid = std::max(30, int(alphas[alphas.size() / 2]) - 12);
        for (int x = bl; x <= br; ++x) if (row[x * 4 + 3] >= solid) { el = x; break; }
        for (int x = br; x >= bl; --x) if (row[x * 4 + 3] >= solid) { er = x; break; }
        if (el < 0 || er - el < 24) continue;
        const int xl = el + 6, xr = er - 8;
        const uint8_t* L = row + xl * 4;
        const uint8_t* R = row + xr * 4;
        const uint8_t l[4] = {L[0], L[1], L[2], L[3]}, r[4] = {R[0], R[1], R[2], R[3]};
        const int a = std::max(el + 3, int(x0)), b = std::min(er - 2, int(x1));
        for (int x = a; x < b; ++x) {
            const float k = Clamp(float(x - xl) / float(xr - xl), 0.0f, 1.0f);
            uint8_t* px = c.bits + (size_t(y) * c.w + x) * 4;
            for (int ch = 0; ch < 4; ++ch) px[ch] = uint8_t(l[ch] + (r[ch] - l[ch]) * k + 0.5f);
        }
    }
}

// Draws with D2D *under* what the canvas holds (a browser's tab strip behind the island).
void PaintUnder(Canvas& c, const Draw& d, const std::function<void(const Draw&)>& fn) {
    GdiFlush();
    std::vector<uint8_t> top(c.bits, c.bits + size_t(c.w) * c.h * 4);
    memset(c.bits, 0, top.size());
    const RECT rc = {0, 0, c.w, c.h};
    c.rt->BindDC(c.dc, &rc);
    c.rt->BeginDraw();
    c.rt->SetTransform(D2D1::Matrix3x2F::Identity());
    fn(d);
    c.rt->EndDraw();
    GdiFlush();
    for (size_t i = 0; i < top.size(); i += 4) {
        const int ta = top[i + 3];
        for (int ch = 0; ch < 4; ++ch) c.bits[i + ch] = uint8_t(std::min(255, top[i + ch] + c.bits[i + ch] * (255 - ta) / 255));
    }
}

// A procedural cover (a different sky for each song), decoded the way the media thread decodes covers, so the
// island samples its accent from it.
PixelsRef MakeCover(int variant) {
    static std::map<int, PixelsRef> cache;
    if (cache.count(variant)) return cache[variant];
    BitmapPixels px;
    px.width = px.height = 256;
    px.bgra.resize(256 * 256 * 4);
    for (int y = 0; y < 256; ++y) {
        for (int x = 0; x < 256; ++x) {
            const float t = y / 255.0f, u = x / 255.0f;
            float r, g, b;
            if (variant == 1) {  // night train: deep blue with a teal glow and a yellow window row
                r = 20 + 30 * u; g = 40 + 120 * (1 - t) * u; b = 90 + 120 * (1 - t);
                if (y > 150 && y < 175 && (x / 22) % 2 == 0 && x > 30 && x < 230) { r = 255; g = 210; b = 110; }
                if (y >= 175) { r *= 0.3f; g *= 0.3f; b *= 0.4f; }
            } else {  // golden hour: amber to rose, a low sun
                r = 250 - 40 * t; g = 170 - 90 * t; b = 70 + 80 * t;
                const float dx = x - 90.0f, dy = y - 170.0f;
                if (dx * dx + dy * dy < 40 * 40) { r = 255; g = 236; b = 170; }
                if (y > 200) { r *= 0.45f; g *= 0.35f; b *= 0.4f; }
            }
            uint8_t* p = px.bgra.data() + (size_t(y) * 256 + x) * 4;
            p[0] = uint8_t(std::clamp(b, 0.0f, 255.0f)), p[1] = uint8_t(std::clamp(g, 0.0f, 255.0f));
            p[2] = uint8_t(std::clamp(r, 0.0f, 255.0f)), p[3] = 255;
        }
    }
    std::vector<uint8_t> png;
    BitmapPixels decoded;
    if (EncodePngBytes(px.width, px.height, px.bgra, &png) && DecodeImageBytesToPixels(png, &decoded)) px = std::move(decoded);
    px.generation = ++g_artGenerationCounter;
    return cache[variant] = PixelsRef(std::move(px));
}

SharedState Track2(double posMs, const wchar_t* title, const wchar_t* artist, int cover, float level = 0.8f) {
    SharedState st = PlainSong(posMs, level);
    st.media.title = title;
    st.media.artist = artist;
    if (cover >= 1) {
        st.media.art = MakeCover(cover);
        st.media.artGeneration = st.media.art->generation;
    }
    return st;
}

void DrawCover(const Draw& d, const PixelsRef& px, D2D1_RECT_F r, float rad, float alpha = 1.0f) {
    if (!px) return;
    ComPtr<ID2D1Bitmap> bmp;
    const D2D1_BITMAP_PROPERTIES bp =
        D2D1::BitmapProperties(D2D1::PixelFormat(DXGI_FORMAT_B8G8R8A8_UNORM, D2D1_ALPHA_MODE_PREMULTIPLIED));
    if (FAILED(d.rt->CreateBitmap(D2D1::SizeU(px->width, px->height), px->bgra.data(), px->width * 4, bp, &bmp))) return;
    ComPtr<ID2D1BitmapBrush> br;
    d.rt->CreateBitmapBrush(bmp.Get(), &br);
    br->SetTransform(D2D1::Matrix3x2F::Scale((r.right - r.left) / px->width, (r.bottom - r.top) / px->height) *
                     D2D1::Matrix3x2F::Translation(r.left, r.top));
    br->SetOpacity(alpha);
    d.rt->FillRoundedRectangle(D2D1::RoundedRect(r, rad, rad), br.Get());
}

// Segoe Fluent Icons, as the island uses.
void Glyph(const Draw& d, const wchar_t* g, D2D1_POINT_2F c, float px, D2D1_COLOR_F col) {
    auto f = d.Font(px, DWRITE_FONT_WEIGHT_NORMAL, L"Segoe Fluent Icons");
    const float h = px * d.s;
    d.Text(g, D2D1::RectF(c.x - h, c.y - h, c.x + h, c.y + h), f.Get(), col, DWRITE_TEXT_ALIGNMENT_CENTER);
}

float PillW(const Draw& d) { return (d.pill.right - d.pill.left) / d.s; }
float PillH(const Draw& d) { return (d.pill.bottom - d.pill.top) / d.s; }

// Text helpers in logical px: left-aligned, centred or right-aligned on a baseline box centred at cy.
void Label(const Draw& d, const std::wstring& t, float x, float cy, float px, D2D1_COLOR_F col,
           DWRITE_FONT_WEIGHT w = DWRITE_FONT_WEIGHT_SEMI_BOLD, float maxW = 600.0f,
           DWRITE_TEXT_ALIGNMENT a = DWRITE_TEXT_ALIGNMENT_LEADING) {
    auto f = d.Font(px, w);
    const float h = px * 1.6f * d.s;
    x = d.pill.left + x * d.s, cy = d.pill.top + cy * d.s;  // logical px from the pill's top-left
    float left = x, right = x + maxW * d.s;
    if (a == DWRITE_TEXT_ALIGNMENT_TRAILING) left = x - maxW * d.s, right = x;
    if (a == DWRITE_TEXT_ALIGNMENT_CENTER) left = x - maxW * d.s * 0.5f, right = x + maxW * d.s * 0.5f;
    d.Text(t, D2D1::RectF(left, cy - h * 0.5f, right, cy + h * 0.5f), f.Get(), col, a);
}

// A placeholder app icon: a rounded tile with the app's letter (the island shows each app's own icon).
void AppTile(const Draw& d, D2D1_RECT_F r, const wchar_t* letter, D2D1_COLOR_F col) {
    const float rad = (r.bottom - r.top) * 0.26f;
    d.RoundRect(r, rad, col);
    auto f = d.Font((r.bottom - r.top) / d.s * 0.52f, DWRITE_FONT_WEIGHT_BOLD);
    d.Text(letter, r, f.Get(), D2D1::ColorF(1, 1, 1, 0.95f), DWRITE_TEXT_ALIGNMENT_CENTER);
}

void Ripple(const Draw& d, D2D1_POINT_2F p, double since) {
    if (since < 0 || since > 0.45) return;
    const float k = float(since / 0.45);
    d.Ring(p, (6 + 18 * k) * d.s, 2.0f * d.s, D2D1::ColorF(1, 1, 1, 0.55f * (1 - k)));
}

// A key cap ("Win", "L").
float KeyCap(const Draw& d, const std::wstring& t, float x, float cy) {
    auto f = d.Font(13, DWRITE_FONT_WEIGHT_SEMI_BOLD);
    const float w = std::max(26.0f * d.s, d.TextWidth(t, f.Get()) + 16 * d.s), h = 26 * d.s;
    const D2D1_RECT_F r = D2D1::RectF(x, cy - h * 0.5f, x + w, cy + h * 0.5f);
    d.RoundRect(D2D1::RectF(r.left, r.top + 2 * d.s, r.right, r.bottom + 2 * d.s), 6 * d.s, D2D1::ColorF(0, 0, 0, 0.45f));
    d.RoundRect(r, 6 * d.s, D2D1::ColorF(0.93f, 0.94f, 0.96f, 1));
    d.Text(t, r, f.Get(), D2D1::ColorF(0.1f, 0.1f, 0.12f), DWRITE_TEXT_ALIGNMENT_CENTER);
    return w;
}

// A coffee cup, for Keep awake (Fluent Icons has none).
void Cup(const Draw& d, D2D1_POINT_2F c, float size, D2D1_COLOR_F col, double t) {
    const float s = size * d.s;
    d.RoundRect(D2D1::RectF(c.x - s * 0.42f, c.y - s * 0.12f, c.x + s * 0.30f, c.y + s * 0.46f), s * 0.12f, col);
    d.rt->DrawEllipse(D2D1::Ellipse(D2D1::Point2F(c.x + s * 0.36f, c.y + s * 0.13f), s * 0.13f, s * 0.14f),
                      d.Brush(col).Get(), s * 0.09f);
    for (int i = 0; i < 2; ++i) {  // steam
        const float x = c.x - s * 0.18f + i * s * 0.24f;
        const float a = 0.55f + 0.35f * float(std::sin(t * 3.0 + i));
        d.rt->DrawLine(D2D1::Point2F(x, c.y - s * 0.22f), D2D1::Point2F(x + s * 0.05f, c.y - s * 0.48f),
                       d.Brush(Fade(col, a)).Get(), s * 0.08f);
    }
}

// Wi-Fi arcs, optionally struck through.
void Wifi(const Draw& d, D2D1_POINT_2F c, float size, D2D1_COLOR_F col, bool off) {
    Glyph(d, L"\xE701", c, size, col);
    if (off) {
        const float s = size * d.s * 0.55f;
        d.rt->DrawLine(D2D1::Point2F(c.x - s, c.y - s), D2D1::Point2F(c.x + s, c.y + s), d.Brush(col).Get(), 2.2f * d.s);
    }
}

// A dark "lock screen" over the part of the desktop the GIF shows (the island can't draw on the lock screen; the
// annotation under the clock says what happens meanwhile).
void LockScreen(const Draw& d, float alpha, const wchar_t* note) {
    if (alpha <= 0.01f) return;
    const float cx = (d.pill.left + d.pill.right) * 0.5f;
    const D2D1_RECT_F scr = D2D1::RectF(cx - 330 * d.s, 0, cx + 330 * d.s, d.pill.top + 190 * d.s);
    d.RoundRect(scr, 0, D2D1::ColorF(0.04f, 0.05f, 0.08f, 0.97f * alpha));
    Glyph(d, L"\xE72E", D2D1::Point2F(cx, d.pill.top + 40 * d.s), 16, D2D1::ColorF(1, 1, 1, 0.8f * alpha));
    Label(d, L"10:42", PillW(d) * 0.5f, 82, 34, D2D1::ColorF(1, 1, 1, 0.95f * alpha), DWRITE_FONT_WEIGHT_SEMI_LIGHT,
          300, DWRITE_TEXT_ALIGNMENT_CENTER);
    if (note) {
        auto f = d.Font(12, DWRITE_FONT_WEIGHT_NORMAL, L"Segoe UI Variable Display", DWRITE_FONT_STYLE_ITALIC);
        d.Text(note, D2D1::RectF(cx - 300 * d.s, d.pill.top + 130 * d.s, cx + 300 * d.s, d.pill.top + 150 * d.s), f.Get(),
               D2D1::ColorF(0.75f, 0.8f, 0.9f, 0.85f * alpha), DWRITE_TEXT_ALIGNMENT_CENTER);
    }
}

// Logical-px point inside the pill.
D2D1_POINT_2F At(const Draw& d, float x, float y) { return D2D1::Point2F(d.pill.left + x * d.s, d.pill.top + y * d.s); }
D2D1_RECT_F Rect(const Draw& d, float l, float t, float r, float b) {
    return D2D1::RectF(d.pill.left + l * d.s, d.pill.top + t * d.s, d.pill.left + r * d.s, d.pill.top + b * d.s);
}

const D2D1_COLOR_F kWhite = D2D1::ColorF(1, 1, 1, 0.97f);
const D2D1_COLOR_F kGrey = D2D1::ColorF(1, 1, 1, 0.62f);
const D2D1_COLOR_F kFaint = D2D1::ColorF(1, 1, 1, 0.09f);
const D2D1_COLOR_F kGreen = D2D1::ColorF(0x30D158);
const D2D1_COLOR_F kAmber = D2D1::ColorF(0xFF9F0A);
const D2D1_COLOR_F kRed = D2D1::ColorF(0xFF453A);
const D2D1_COLOR_F kWhatsApp = D2D1::ColorF(0x25B366);
const D2D1_COLOR_F kBank = D2D1::ColorF(0x2D5BD8);
const D2D1_COLOR_F kSpotify = D2D1::ColorF(0x1DB954);
const D2D1_COLOR_F kChrome = D2D1::ColorF(0xDB4437);
const D2D1_COLOR_F kDiscord = D2D1::ColorF(0x5865F2);
const D2D1_COLOR_F kMail = D2D1::ColorF(0x0F6CBD);

// ── 1. Hover intent ─────────────────────────────────────────────────────────────────────────────────────────────
// A trip to a browser tab next to the island. Today any touch opens it over the tabs; with hover intent it only
// swells as the pointer passes, opens after a 200 ms rest, and waits 300 ms before closing.
Frame HoverFrame(double t, bool fixed) {
    Frame f;
    f.state = Song(15200 + t * 1000.0);
    f.lyricsPill = true;
    const Settings s = GetSettingsCopy();
    const float cw = kCollapsedLyricsWidth, ch = 44.0f, ew = MediaLayout::kExpandedWidth, eh = MediaExpandedHeight(s);
    // When the pointer is over the island.
    double openAt = -1, closeAt = -1;
    if (!fixed) { openAt = 1.00; closeAt = 2.70; }       // today: the brush on the way to the tab opens it
    else { openAt = 3.55; closeAt = 5.30 + 0.30; }       // hover intent: 200 ms rest, 300 ms grace
    Track tw{{{0, cw}, {openAt, ew}, {closeAt, cw}}}, th{{{0, ch}, {openAt, eh}, {closeAt, ch}}};
    f.width = tw.At(t);
    f.height = th.At(t);
    f.expanded = f.height > 70.0f;
    f.lyricsPill = !f.expanded;
    // The pointer's path (logical px from the pill's top-left, collapsed): up from below-left, across the island's
    // right end, onto the "Docs" tab right of it; later (fixed) back to rest on the island.
    const auto path = [&](double tt) -> D2D1_POINT_2F {
        struct K { double t; float x, y; };
        static const K a[] = {{0.0, 120, 150}, {0.7, 250, 60}, {1.0, 300, 30}, {1.25, 335, 20}, {1.5, 342, 20}, {2.6, 342, 20},
                              {3.0, 230, 60}, {3.3, 200, 22}, {5.0, 200, 22}, {5.4, 170, 160}, {7.0, 170, 160}};
        size_t i = 0;
        while (i + 2 < std::size(a) && tt > a[i + 1].t) ++i;
        const float k = Ease(float((tt - a[i].t) / (a[i + 1].t - a[i].t)));
        return D2D1::Point2F(Lerp(a[i].x, a[i + 1].x, k), Lerp(a[i].y, a[i + 1].y, k));
    };
    // The swell while the pointer is over the collapsed island (hover intent only).
    float swell = 0.0f;
    if (fixed) {
        const auto over = [&](double tt) { const auto p = path(tt); return p.x >= 0 && p.x <= cw && p.y >= 0 && p.y <= ch; };
        for (double back = 0; back < 0.15; back += 1.0 / 120) {
            if (over(t - back) && !f.expanded) { swell = std::max(swell, 1.0f - float(back / 0.15)); }
        }
        swell = Ease(swell);
    }
    f.scaleW = 1.0f + 0.035f * swell;
    f.scaleH = 1.0f + 0.06f * swell;
    const bool clickedTab = fixed && t >= 1.62;
    f.erase = [=](Canvas& c, const Draw& d) {
        // The browser's tab strip, behind the island, across the top of the screen.
        PaintUnder(c, d, [&](const Draw& u) {
            const float cx = (u.pill.left + u.pill.right) * 0.5f, y0 = u.pill.top - 8 * u.s;
            u.RoundRect(D2D1::RectF(cx - 520 * u.s, y0, cx + 520 * u.s, y0 + 46 * u.s), 0, D2D1::ColorF(0x202124));
            const wchar_t* names[] = {L"Inbox", L"Lecture 7 notes", L"Docs", L"Timetable"};
            const float xs[] = {-480, -320, 172, 312};
            for (int i = 0; i < 4; ++i) {
                const bool active = (i == 2 && clickedTab) || (i == 1 && !clickedTab);
                const D2D1_RECT_F tr = D2D1::RectF(cx + xs[i] * u.s, y0 + 8 * u.s, cx + (xs[i] + 150) * u.s, y0 + 42 * u.s);
                u.RoundRect(tr, 8 * u.s, active ? D2D1::ColorF(0x35363A) : D2D1::ColorF(0x202124));
                Label(u, names[i], (tr.left - u.pill.left) / u.s + 14, ((tr.top + tr.bottom) * 0.5f - u.pill.top) / u.s, 12, D2D1::ColorF(1, 1, 1, active ? 0.92f : 0.6f),
                      DWRITE_FONT_WEIGHT_NORMAL, 130);
            }
        });
    };
    const double clickAt = 1.62;
    f.paint = [=](Draw& d) {
        const float cx = (d.pill.left + d.pill.right) * 0.5f;
        if (swell > 0.01f) d.RoundRectStroke(d.pill, d.radius, Fade(d.accent, 0.35f * swell), 2.0f * d.s);
        // Pointer in collapsed-pill coordinates (the island grows from its centre).
        const float left0 = cx - cw * 0.5f * d.s, top0 = d.pill.top;
        const D2D1_POINT_2F p = path(t);
        const D2D1_POINT_2F sp = D2D1::Point2F(left0 + p.x * d.s, top0 + p.y * d.s);
        Ripple(d, sp, t - clickAt);
        d.Cursor(sp, t - clickAt >= 0 && t - clickAt < 0.12);
        if (!fixed && t > clickAt && t < 2.6) {
            Label(d, L"the click lands on the island, not the tab", PillW(d) * 0.5f, PillH(d) + 18, 12, D2D1::ColorF(1, 0.75f, 0.7f, 0.95f),
                  DWRITE_FONT_WEIGHT_NORMAL, 400, DWRITE_TEXT_ALIGNMENT_CENTER);
        }
    };
    return f;
}

// ── 2. Tab strip ────────────────────────────────────────────────────────────────────────────────────────────────
WeatherSnapshot g_weather;
AirQualitySnapshot g_air;
std::vector<std::wstring> g_tabNames;

SharedState IdleState() {
    SharedState st;
    st.weather = g_weather;
    st.airQuality = g_air;
    return st;
}

Frame TabsFrame(double t) {
    Frame f;
    f.state = IdleState();
    f.kind = IslandKind::Idle;
    f.expanded = true;
    const Settings s = GetSettingsCopy();
    const int n = int(g_tabNames.size());
    const int weather = WeatherTabIndexIn(s, false);
    const int aq = weather + 1;
    const double clickAt = 1.95, wheelAt = 3.9;
    const int tab = t < clickAt ? 0 : t < wheelAt ? weather : aq;
    f.idleTab = tab;
    // Indicator position, eased between tabs like the island's tab spring.
    const auto ind = [=](double tt) {
        if (tt < clickAt) return 0.0f;
        if (tt < wheelAt) return Lerp(0.0f, float(weather), EaseOut(float((tt - clickAt) / 0.35)));
        return Lerp(float(weather), float(aq), EaseOut(float((tt - wheelAt) / 0.35)));
    };
    // Pointer: in from the right, down the dots, rests on Weather, clicks; later to the middle and scrolls.
    const auto ptr = [=](double tt, float spacing) -> D2D1_POINT_2F {
        const float dotsX = 380 - 11, y0 = 92 - spacing * (n - 1) * 0.5f;
        struct K { double t; float x, y; };
        const K a[] = {{0.0, 470, 230}, {0.8, dotsX + 2, y0 - 6}, {1.6, dotsX + 2, y0 + spacing * weather}, {2.4, dotsX + 2, y0 + spacing * weather},
                       {3.1, 230, 120}, {6.5, 230, 120}};
        size_t i = 0;
        while (i + 2 < std::size(a) && tt > a[i + 1].t) ++i;
        const float k = Ease(float((tt - a[i].t) / (a[i + 1].t - a[i].t)));
        return D2D1::Point2F(Lerp(a[i].x, a[i + 1].x, k), Lerp(a[i].y, a[i + 1].y, k));
    };
    f.erase = [=](Canvas& c, const Draw& d) {
        ClearInside(c, d.pill, d.radius, d.pill.right - 20 * d.s, d.pill.right);  // today's 5 px dots
    };
    f.paint = [=](Draw& d) {
        const float spacing = 11.0f, r = 3.0f;
        const float dotsX = 380 - 11, y0 = 92 - spacing * (n - 1) * 0.5f;
        const D2D1_POINT_2F p = ptr(t, spacing);
        const bool overDots = std::fabs(p.x - dotsX) < 12 && p.y > y0 - 12 && p.y < y0 + spacing * (n - 1) + 12;
        static float hoverA = 0;
        const float wantA = overDots ? 1.0f : 0.0f;
        hoverA += (wantA - hoverA) * 0.25f;
        if (hoverA > 0.01f) {  // the column lights up under the pointer
            d.RoundRect(Rect(d, dotsX - 8, y0 - 11, dotsX + 8, y0 + spacing * (n - 1) + 11), 8 * d.s, Fade(kFaint, hoverA * 0.9f));
        }
        const int hovered = overDots ? std::clamp(int(std::lround((p.y - y0) / spacing)), 0, n - 1) : -1;
        const float pos = ind(t);
        for (int i = 0; i < n; ++i) {
            const float under = Ease(Clamp(1.0f - std::fabs(pos - i), 0.0f, 1.0f));
            const float rr = (i == hovered ? 4.0f : r);
            d.Circle(At(d, dotsX, y0 + spacing * i), rr * d.s, D2D1::ColorF(1, 1, 1, (i == hovered ? 0.85f : 0.40f) * (1 - under)));
        }
        d.RoundRect(Rect(d, dotsX - r, y0 + spacing * pos - r - 2.4f, dotsX + r, y0 + spacing * pos + r + 2.4f), r * d.s,
                    D2D1::ColorF(1, 1, 1, 0.95f));
        // The name: of the dot under the pointer, or for 1.6 s after a page change ("Air quality · 4/8").
        std::wstring label;
        float labelY = 0;
        if (hovered >= 0) {
            label = g_tabNames[size_t(hovered)];
            labelY = y0 + spacing * hovered;
        } else {
            const double since = t >= wheelAt ? t - wheelAt : t - clickAt;
            if (since >= 0 && since < 1.6) {
                const int idx = t >= wheelAt ? aq : weather;
                label = g_tabNames[size_t(idx)] + L" · " + std::to_wstring(idx + 1) + L"/" + std::to_wstring(n);
                labelY = y0 + spacing * pos;
            }
        }
        if (!label.empty()) {
            auto fnt = d.Font(11.5f, DWRITE_FONT_WEIGHT_SEMI_BOLD);
            const float w = d.TextWidth(label, fnt.Get()) / d.s + 18;
            const D2D1_RECT_F lr = Rect(d, dotsX - 14 - w, labelY - 11, dotsX - 14, labelY + 11);
            d.RoundRect(lr, 11 * d.s, D2D1::ColorF(0.17f, 0.17f, 0.19f, 0.96f));
            d.Text(label, lr, fnt.Get(), kWhite, DWRITE_TEXT_ALIGNMENT_CENTER);
        }
        // The pointer, and the wheel turning.
        const D2D1_POINT_2F sp = At(d, p.x, p.y);
        Ripple(d, sp, t - clickAt);
        if (t > wheelAt - 0.3 && t < wheelAt + 0.5) {
            const float k = float((t - (wheelAt - 0.3)) / 0.8);
            Glyph(d, L"\xE70D", D2D1::Point2F(sp.x + 26 * d.s, sp.y + (8 + 10 * k) * d.s), 12, D2D1::ColorF(1, 1, 1, 0.9f * (1 - k)));
        }
        d.Cursor(sp, t - clickAt >= 0 && t - clickAt < 0.12);
    };
    return f;
}

// ── 3. Notifications ────────────────────────────────────────────────────────────────────────────────────────────
struct Toast { const wchar_t* tile; D2D1_COLOR_F color; const wchar_t* app; const wchar_t* title; const wchar_t* body; };
const Toast kToasts[] = {
    {L"W", kWhatsApp, L"WhatsApp", L"Aarav", L"Are you coming to the lab at 3?"},
    {L"B", kBank, L"MyBank", L"MyBank", L"482913 is your login code. Don't share it."},
    {L"W", kWhatsApp, L"WhatsApp", L"Riya", L"sent a photo"},
};

Frame NotifyFrame(double t) {
    Frame f;
    f.state = Song(18000 + t * 1000.0);
    const double t1 = 0.8, t2 = 2.7, t3 = 5.9, hoverAt = 6.6, openAt = 7.4, endAt = 8.4;
    const bool shown = t >= t1 && t < endAt;
    const bool tall = t >= hoverAt && t < endAt;
    Track tw{{{0, kCollapsedLyricsWidth}, {t1, 380}, {endAt, kCollapsedLyricsWidth}}};
    Track th{{{0, 44}, {t1, 58}, {hoverAt, 74}, {endAt, 44}}};
    f.width = tw.At(t);
    f.height = th.At(t);
    f.lyricsPill = true;
    if (!shown && t < t1) { f.width = 0; f.height = 0; }
    const int idx = t < t2 ? 0 : t < t3 ? 1 : 2;
    const double since = idx == 0 ? t - t1 : idx == 1 ? t - t2 : t - t3;
    const double copyAt = 4.3;
    f.erase = [=](Canvas& c, const Draw& d) {
        if (shown || (t >= endAt && t < endAt + 0.25)) ClearInside(c, d.pill, d.radius);
    };
    f.paint = [=](Draw& d) {
        const float W = PillW(d), H = PillH(d);
        const D2D1_POINT_2F mouse = idx == 1 ? At(d, Lerp(150, W - 58, Ease(float((t - 3.7) / 0.5))), Lerp(110, H * 0.5f, Ease(float((t - 3.7) / 0.5))))
                                             : At(d, Lerp(W - 58, 150, Ease(float((t - 6.2) / 0.4))), Lerp(H * 0.5f, H * 0.5f + 4, Ease(float((t - 6.2) / 0.4))));
        if (shown && W > 200) {
            const Toast& n = kToasts[idx];
            const float in = Ease(float(since / 0.28));
            const float dy = (1 - in) * 10;  // the next one rises in
            const float openK = idx == 2 && t >= openAt ? Ease(float((t - openAt) / 0.25)) : 0.0f;
            const float a = in * (1 - openK);
            AppTile(d, Rect(d, 14, H * 0.5f - 17 + dy, 48, H * 0.5f + 17 + dy), n.tile, Fade(n.color, a));
            const float tx = 60, right = W - (idx == 1 ? 118 : 60);
            const bool full = tall && idx == 2;
            Label(d, n.title, tx, H * 0.5f - (full ? 17 : 9) + dy, 13.5f, Fade(kWhite, a), DWRITE_FONT_WEIGHT_SEMI_BOLD, right - tx);
            std::wstring body = n.body;
            if (idx == 1 && t >= copyAt) body = L"Not saved to history · clears in 60 s";
            Label(d, body, tx, H * 0.5f + (full ? 1 : 9) + dy, 12, Fade(kGrey, a), DWRITE_FONT_WEIGHT_NORMAL, right - tx);
            if (full) Label(d, L"WhatsApp · now · click to open WhatsApp", tx, H * 0.5f + 19, 11, Fade(D2D1::ColorF(1, 1, 1, 0.45f), a),
                            DWRITE_FONT_WEIGHT_NORMAL, right - tx);
            // Right side: how many more are waiting, or the code's button.
            const int more = 2 - idx;
            if (idx == 1) {
                const bool copied = t >= copyAt;
                const D2D1_RECT_F b = Rect(d, W - 110, H * 0.5f - 14, W - 16, H * 0.5f + 14);
                d.RoundRect(b, 14 * d.s, copied ? Fade(kGreen, 0.28f * a) : Fade(d.accent, 0.30f * a));
                auto bf = d.Font(12.5f, DWRITE_FONT_WEIGHT_SEMI_BOLD);
                d.Text(copied ? L"✓ Copied" : L"Copy code", b, bf.Get(), Fade(kWhite, a), DWRITE_TEXT_ALIGNMENT_CENTER);
            } else if (more > 0) {
                const D2D1_RECT_F b = Rect(d, W - 52, H * 0.5f - 11, W - 16, H * 0.5f + 11);
                d.RoundRect(b, 11 * d.s, D2D1::ColorF(1, 1, 1, 0.14f * a));
                auto bf = d.Font(11.5f, DWRITE_FONT_WEIGHT_SEMI_BOLD);
                d.Text(L"+" + std::to_wstring(more), b, bf.Get(), Fade(kWhite, a), DWRITE_TEXT_ALIGNMENT_CENTER);
            }
            if (idx == 2 && t >= openAt) {
                const float k = Ease(float((t - openAt) / 0.25));
                Glyph(d, L"\xE8A7", At(d, W * 0.5f - 72, H * 0.5f), 14, Fade(kWhite, k));
                Label(d, L"Opening WhatsApp…", W * 0.5f - 56, H * 0.5f, 13.5f, Fade(kWhite, k), DWRITE_FONT_WEIGHT_SEMI_BOLD, 200);
            }
        }
        if (t > 3.6 && t < 8.2) {
            const double click = idx == 1 ? t - copyAt : t - openAt;
            Ripple(d, mouse, click);
            d.Cursor(mouse, click >= 0 && click < 0.12);
        }
    };
    return f;
}

// ── 4. Peek on track change, swipe to skip ──────────────────────────────────────────────────────────────────────
Frame PeekFrame(double t) {
    Frame f;
    const double change = 1.0, swipe = 4.3, swipeEnd = 4.75;
    const int song = t < change ? 0 : t < swipeEnd ? 1 : 2;
    const wchar_t* titles[] = {L"Paper Lanterns", L"Midnight Train", L"Golden Hour"};
    const wchar_t* artists[] = {L"The Night Shift", L"The Night Shift", L"Kavi & the Coast"};
    f.state = Track2(30000 + t * 1000.0, titles[song], artists[song], song);
    const float base = 150.0f, wide = 330.0f;
    const bool peek = (t >= change && t < change + 2.6) || (t >= swipeEnd && t < swipeEnd + 2.4);
    Track tw{{{0, base}, {change, wide}, {change + 2.6, base}, {swipe, base}, {swipeEnd, wide}, {swipeEnd + 2.4, base}}};
    f.width = tw.At(t);
    f.height = 44.0f;
    f.erase = [=](Canvas& c, const Draw& d) {
        if (PillW(d) > base + 6 || (t >= swipe && t < swipeEnd)) ClearInside(c, d.pill, d.radius);
    };
    f.paint = [=](Draw& d) {
        const float W = PillW(d), H = PillH(d);
        const bool painted = W > base + 6 || (t >= swipe && t < swipeEnd);
        if (painted) {
            d.rt->PushAxisAlignedClip(d.pill, D2D1_ANTIALIAS_MODE_PER_PRIMITIVE);
            const auto content = [&](int sIdx, float offset, float alpha) {
                const float cs = 30;
                DrawCover(d, sIdx == 0 ? CoverArt() : MakeCover(sIdx), Rect(d, 8 + offset, H * 0.5f - cs * 0.5f, 8 + cs + offset, H * 0.5f + cs * 0.5f),
                          cs * 0.5f * d.s, alpha);
                const float reveal = Clamp((W - base) / (wide - base), 0.0f, 1.0f);
                if (reveal > 0.05f) {
                    Label(d, titles[sIdx], 48 + offset, H * 0.5f - 7, 13, Fade(kWhite, alpha * reveal), DWRITE_FONT_WEIGHT_SEMI_BOLD, W - 70);
                    Label(d, artists[sIdx], 48 + offset, H * 0.5f + 8, 11.5f, Fade(kGrey, alpha * reveal), DWRITE_FONT_WEIGHT_NORMAL, W - 70);
                } else {  // the narrow pill's bars, as the island draws them
                    for (int i = 0; i < 4; ++i) {
                        const float h = 6 + 8 * float(0.5 + 0.5 * std::sin(t * 9 + i * 1.7));
                        d.RoundRect(Rect(d, W - 30 + i * 5 + offset, H * 0.5f - h * 0.5f, W - 27 + i * 5 + offset, H * 0.5f + h * 0.5f), 1.5f * d.s,
                                    Fade(d.accent, alpha));
                    }
                }
            };
            if (t >= swipe && t < swipeEnd) {
                const float k = Ease(float((t - swipe) / (swipeEnd - swipe)));
                content(1, -W * k, 1 - k);
                content(2, W * (1 - k), k);
            } else {
                content(song, 0, 1);
            }
            d.rt->PopAxisAlignedClip();
        }
        // Two fingers on the touchpad, sliding left.
        if (t >= swipe - 0.35 && t < swipeEnd + 0.1) {
            const float k = Ease(float((t - (swipe - 0.35)) / 0.8));
            for (int i = 0; i < 2; ++i) {
                const D2D1_POINT_2F p = At(d, W * 0.5f + 40 - 90 * k + i * 22, H + 26 + i * 4);
                d.Circle(p, 9 * d.s, D2D1::ColorF(1, 1, 1, 0.30f));
                d.Ring(p, 9 * d.s, 1.5f * d.s, D2D1::ColorF(1, 1, 1, 0.7f));
            }
            Label(d, L"two-finger swipe ← next track", W * 0.5f, H + 52, 11.5f, D2D1::ColorF(1, 1, 1, 0.75f), DWRITE_FONT_WEIGHT_NORMAL, 300,
                  DWRITE_TEXT_ALIGNMENT_CENTER);
        }
        (void)peek;
    };
    return f;
}

// ── 5. Volume mixer ─────────────────────────────────────────────────────────────────────────────────────────────
Frame MixerFrame(double t) {
    Frame f;
    f.state = Song(20000 + t * 1000.0);
    f.kind = IslandKind::Idle;
    f.expanded = true;
    f.idleTab = 0;  // drawn over the plain Clock tab; the mixer is its own tab
    Track th{{{0, 36}, {0.25, 184}}}, tw{{{0, 200}, {0.25, 380}}};
    f.width = tw.At(t);
    f.height = th.At(t);
    const double dragA = 1.4, dragB = 2.5, muteAt = 3.3, outAt = 4.7;
    f.erase = [=](Canvas& c, const Draw& d) { ClearInside(c, d.pill, d.radius); };
    f.paint = [=](Draw& d) {
        const float W = PillW(d), H = PillH(d);
        if (W < 300 || H < 150) return;
        const float a = Ease(Clamp(float((t - 0.25) / 0.25), 0.0f, 1.0f));
        // The island's own tab dots (today's style), with one more for the new tab, which is the one open.
        {
            const int n = int(g_tabNames.size()) + 1;
            const float y0 = H * 0.5f - 9.0f * (n - 1) * 0.5f;
            for (int i = 0; i < n - 1; ++i) d.Circle(At(d, W - 10, y0 + 9.0f * i), 2.5f * d.s, D2D1::ColorF(1, 1, 1, 0.22f * a));
            const float cy = y0 + 9.0f * (n - 1);
            d.RoundRect(Rect(d, W - 12.5f, cy - 4.7f, W - 7.5f, cy + 4.7f), 2.5f * d.s, D2D1::ColorF(1, 1, 1, 0.9f * a));
        }
        Label(d, L"Sound", 24, 22, 15, Fade(kWhite, a), DWRITE_FONT_WEIGHT_SEMI_BOLD);
        Label(d, L"Volume 64%", W - 28, 22, 12, Fade(kGrey, a), DWRITE_FONT_WEIGHT_NORMAL, 200, DWRITE_TEXT_ALIGNMENT_TRAILING);
        // Outputs.
        const bool buds = t >= outAt;
        struct Out { const wchar_t* g; const wchar_t* name; bool on; };
        const Out outs[] = {{L"\xE7F5", L"Speakers", !buds}, {L"\xE7F6", L"Galaxy Buds2 Pro", buds}, {L"\xE7F6", L"Headphones", false}};
        float x = 24;
        auto cf = d.Font(11.5f, DWRITE_FONT_WEIGHT_SEMI_BOLD);
        D2D1_RECT_F budsChip{};
        for (const Out& o : outs) {
            const float w = d.TextWidth(o.name, cf.Get()) / d.s + 40;
            const D2D1_RECT_F r = Rect(d, x, 38, x + w, 62);
            if (o.name[0] == L'G') budsChip = r;
            d.RoundRect(r, 12 * d.s, o.on ? Fade(d.accent, 0.85f * a) : Fade(kFaint, a));
            Glyph(d, o.g, D2D1::Point2F(r.left + 15 * d.s, (r.top + r.bottom) * 0.5f), 11, Fade(kWhite, a));
            d.Text(o.name, D2D1::RectF(r.left + 27 * d.s, r.top, r.right - 6 * d.s, r.bottom), cf.Get(), Fade(kWhite, a));
            x += w + 6;
        }
        // Apps.
        struct App { const wchar_t* tile; D2D1_COLOR_F col; const wchar_t* name; float vol; };
        const float chrome = t < dragA ? 0.55f : Lerp(0.55f, 0.25f, Ease(float((t - dragA) / (dragB - dragA))));
        const App apps[] = {{L"S", kSpotify, L"Spotify", 0.80f}, {L"C", kChrome, L"Chrome", chrome}, {L"D", kDiscord, L"Discord", 1.0f}};
        D2D1_POINT_2F mouse = At(d, 300, 220), knobChrome{}, muteDiscord{};
        for (int i = 0; i < 3; ++i) {
            const float y = 86 + i * 31;
            const App& ap = apps[i];
            AppTile(d, Rect(d, 24, y - 11, 46, y + 11), ap.tile, Fade(ap.col, a));
            Label(d, ap.name, 56, y, 12.5f, Fade(kWhite, a), DWRITE_FONT_WEIGHT_SEMI_BOLD, 80);
            const bool muted = i == 2 && t >= muteAt;
            const float x0 = 132, x1 = W - 92;
            d.RoundRect(Rect(d, x0, y - 2.5f, x1, y + 2.5f), 2.5f * d.s, Fade(kFaint, a * 1.4f));
            const float fx = x0 + (x1 - x0) * ap.vol;
            d.RoundRect(Rect(d, x0, y - 2.5f, fx, y + 2.5f), 2.5f * d.s, muted ? Fade(kGrey, 0.35f * a) : Fade(kWhite, 0.9f * a));
            // Live level under the slider (what the app is playing right now).
            const float lvl = muted ? 0.0f : ap.vol * float(0.55 + 0.45 * std::fabs(std::sin(t * (5.0 + i * 1.3) + i)));
            d.RoundRect(Rect(d, x0, y + 5, x0 + (x1 - x0) * lvl, y + 7), 1 * d.s, Fade(i == 0 ? kSpotify : d.accent, 0.8f * a));
            d.Circle(At(d, fx, y), 6.5f * d.s, Fade(kWhite, a));
            if (i == 1) knobChrome = At(d, fx, y);
            Label(d, muted ? L"Muted" : std::to_wstring(int(std::lround(ap.vol * 100))) + L"%", W - 84, y, 11.5f, Fade(kGrey, a),
                  DWRITE_FONT_WEIGHT_NORMAL, 50);
            const D2D1_POINT_2F mb = At(d, W - 34, y);
            d.Circle(mb, 12 * d.s, muted ? Fade(kRed, 0.30f * a) : Fade(kFaint, a));
            Glyph(d, muted ? L"\xE74F" : L"\xE767", mb, 11, Fade(kWhite, a));
            if (i == 2) muteDiscord = mb;
        }
        if (t >= outAt && t < outAt + 1.6) {
            Label(d, L"Output: Galaxy Buds2 Pro", W * 0.5f, H - 14, 11, Fade(kGrey, Ease(float((t - outAt) / 0.2))), DWRITE_FONT_WEIGHT_NORMAL, 300,
                  DWRITE_TEXT_ALIGNMENT_CENTER);
        }
        // The pointer: drags Chrome down, mutes Discord, picks the buds.
        const auto lerpP = [](D2D1_POINT_2F a, D2D1_POINT_2F b, float k) { return D2D1::Point2F(Lerp(a.x, b.x, k), Lerp(a.y, b.y, k)); };
        const D2D1_POINT_2F start = At(d, W * 0.7f, H + 30);
        const D2D1_POINT_2F chromeStart = At(d, 132 + (W - 92 - 132) * 0.55f, 86 + 31);
        const D2D1_POINT_2F budsC = D2D1::Point2F((budsChip.left + budsChip.right) * 0.5f, (budsChip.top + budsChip.bottom) * 0.5f);
        double click = -1;
        if (t < dragA) mouse = lerpP(start, chromeStart, Ease(float((t - 0.6) / 0.7)));
        else if (t < dragB) mouse = knobChrome;
        else if (t < muteAt) mouse = lerpP(knobChrome, muteDiscord, Ease(float((t - dragB - 0.2) / 0.5))), click = t - muteAt;
        else if (t < outAt) mouse = lerpP(muteDiscord, budsC, Ease(float((t - muteAt - 0.5) / 0.6))), click = t - (t < muteAt + 0.5 ? muteAt : outAt);
        else mouse = budsC, click = t - outAt;
        if (t >= muteAt && t < muteAt + 0.5) click = t - muteAt;
        if (a > 0.5f) {
            Ripple(d, mouse, click);
            d.Cursor(mouse, (t >= dragA && t < dragB) || (click >= 0 && click < 0.12));
        }
    };
    return f;
}

// ── 5b. The Sound tab, one output per app ───────────────────────────────────────────────────────────────────────
// The chips on top stay what they are: the main output, switched with one click. New: a button on each app's row that
// shows where it plays. Two outputs: a click sends the app to the other one, another click back to the main one.
// Three or more: a click asks "Play Steam on…" and the chips on top are the answer. Picking the main output = follow it.
Frame RouteFrame(double t, bool three) {
    Frame f;
    f.state = Song(20000 + t * 1000.0);
    f.kind = IslandKind::Idle;
    f.expanded = true;
    f.idleTab = 0;
    Track th{{{0, 36}, {0.25, 184}}}, tw{{{0, 200}, {0.25, 380}}};
    f.width = tw.At(t);
    f.height = th.At(t);
    f.erase = [=](Canvas& c, const Draw& d) { ClearInside(c, d.pill, d.radius); };
    f.paint = [=](Draw& d) {
        const float W = PillW(d), H = PillH(d);
        if (W < 300 || H < 150) return;
        const float a = Ease(Clamp(float((t - 0.25) / 0.25), 0.0f, 1.0f));
        // Where things play, and when the pointer changes it.
        const double steamOut = 1.7, mainSpk = 4.0, mainBuds = 6.0, steamBack = 8.2;  // two outputs
        const double ask = 1.7, pick = 3.2;                                            // three
        const int steamPin = three ? (t >= pick ? 2 : -1) : (t >= steamOut && t < steamBack ? 0 : -1);
        const int mainOut = three ? 1 : (t >= mainSpk && t < mainBuds ? 0 : 1);
        const float pinK = three ? Ease(float((t - pick) / 0.25)) : Ease(float((t - steamOut) / 0.25)) - Ease(float((t - steamBack) / 0.25));
        const float spkMain = three ? 0.0f : Ease(float((t - mainSpk) / 0.25)) - Ease(float((t - mainBuds) / 0.25));
        const float asking = three ? Ease(float((t - ask) / 0.2)) - Ease(float((t - pick) / 0.2)) : 0.0f;
        {
            const int n = int(g_tabNames.size()) + 1;
            const float y0 = H * 0.5f - 9.0f * (n - 1) * 0.5f;
            for (int i = 0; i < n - 1; ++i) d.Circle(At(d, W - 10, y0 + 9.0f * i), 2.5f * d.s, D2D1::ColorF(1, 1, 1, 0.22f * a));
            const float cy = y0 + 9.0f * (n - 1);
            d.RoundRect(Rect(d, W - 12.5f, cy - 4.7f, W - 7.5f, cy + 4.7f), 2.5f * d.s, D2D1::ColorF(1, 1, 1, 0.9f * a));
        }
        Label(d, L"Sound", 24, 22, 15, Fade(kWhite, a * (1 - asking)));
        Label(d, L"Play Steam on…", 24, 22, 15, Fade(kWhite, a * asking));
        Label(d, mainOut == 0 ? L"Volume 60%" : L"Volume 38%", W - 28, 22, 12, Fade(kGrey, a * (1 - asking)), DWRITE_FONT_WEIGHT_NORMAL, 200,
              DWRITE_TEXT_ALIGNMENT_TRAILING);
        // Outputs.
        struct Out { const wchar_t* g; const wchar_t* name; };
        const std::vector<Out> outs = three ? std::vector<Out>{{L"\xE7F5", L"Speaker"}, {L"\xE7F6", L"Buds3 Pro"}, {L"\xE7F4", L"Monitor"}}
                                            : std::vector<Out>{{L"\xE7F5", L"Speaker"}, {L"\xE7F6", L"Buds3 Pro"}};
        auto cf = d.Font(11.5f, DWRITE_FONT_WEIGHT_SEMI_BOLD);
        D2D1_POINT_2F chipAt[3]{};
        float x = 24;
        const int target = three ? 2 : 0;
        const D2D1_COLOR_F steamCol = D2D1::ColorF(0x2A6FB5);
        for (int i = 0; i < int(outs.size()); ++i) {
            const float mini = i == target ? pinK : 0.0f;  // Steam's small icon on the output it was sent to
            const float w = d.TextWidth(outs[i].name, cf.Get()) / d.s + 40 + 20 * mini;
            const D2D1_RECT_F r = Rect(d, x, 38, x + w, 62);
            const float on = i == 0 ? spkMain : i == 1 ? 1 - spkMain : 0.0f;
            d.RoundRect(r, 12 * d.s, Fade(kFaint, a * (1 - on)));
            d.RoundRect(r, 12 * d.s, Fade(d.accent, 0.85f * a * on));
            const D2D1_RECT_F in = D2D1::RectF(r.left + 0.75f * d.s, r.top + 0.75f * d.s, r.right - 0.75f * d.s, r.bottom - 0.75f * d.s);
            if (mini * (1 - on) > 0.01f) {
                ComPtr<ID2D1SolidColorBrush> b;
                d.rt->CreateSolidColorBrush(Fade(d.accent, 0.85f * a * mini * (1 - on)), &b);
                d.rt->DrawRoundedRectangle(D2D1::RoundedRect(in, 11.2f * d.s, 11.2f * d.s), b.Get(), 1.5f * d.s);
            }
            if (asking > 0.01f) {
                ComPtr<ID2D1SolidColorBrush> b;
                d.rt->CreateSolidColorBrush(D2D1::ColorF(1, 1, 1, asking * a * (0.55f + 0.3f * float(std::sin(t * 7)))), &b);
                d.rt->DrawRoundedRectangle(D2D1::RoundedRect(in, 11.2f * d.s, 11.2f * d.s), b.Get(), 1.5f * d.s);
            }
            Glyph(d, outs[i].g, D2D1::Point2F(r.left + 15 * d.s, (r.top + r.bottom) * 0.5f), 11, Fade(kWhite, a));
            d.Text(outs[i].name, D2D1::RectF(r.left + 27 * d.s, r.top, r.right, r.bottom), cf.Get(), Fade(kWhite, a));
            if (mini > 0.5f) AppTile(d, Rect(d, x + w - 25, 42.5f, x + w - 10, 57.5f), L"S", Fade(steamCol, a * (mini * 2 - 1)));
            chipAt[i] = D2D1::Point2F((r.left + r.right) * 0.5f, (r.top + r.bottom) * 0.5f);
            x += w + 6;
        }
        // Apps. The slider gives up some width for the new button.
        struct App { const wchar_t* tile; D2D1_COLOR_F col; const wchar_t* name; float vol; };
        const App apps[] = {{L"S", kSpotify, L"Spotify", 0.80f}, {L"C", kChrome, L"Chrome", 0.55f}, {L"S", steamCol, L"Steam", 1.0f}};
        D2D1_POINT_2F steamBtn{};
        for (int i = 0; i < 3; ++i) {
            const float y = 86.0f + i * 31, dim = i == 2 ? 1.0f : 1 - 0.65f * asking, k = a * dim;
            const App& ap = apps[i];
            AppTile(d, Rect(d, 24, y - 11, 46, y + 11), ap.tile, Fade(ap.col, k));
            Label(d, ap.name, 56, y, 12.5f, Fade(kWhite, k), DWRITE_FONT_WEIGHT_SEMI_BOLD, 74);
            const float x0 = 132, x1 = W - 126;
            d.RoundRect(Rect(d, x0, y - 2.5f, x1, y + 2.5f), 2.5f * d.s, Fade(kFaint, k * 1.4f));
            const float fx = x0 + (x1 - x0) * ap.vol;
            d.RoundRect(Rect(d, x0, y - 2.5f, fx, y + 2.5f), 2.5f * d.s, Fade(kWhite, 0.9f * k));
            const float lvl = ap.vol * float(0.55 + 0.45 * std::fabs(std::sin(t * (5.0 + i * 1.3) + i)));
            d.RoundRect(Rect(d, x0, y + 5, x0 + (x1 - x0) * lvl, y + 7), 1 * d.s, Fade(i == 0 ? kSpotify : d.accent, 0.8f * k));
            d.Circle(At(d, fx, y), 6.5f * d.s, Fade(kWhite, k));
            Label(d, std::to_wstring(int(std::lround(ap.vol * 100))) + L"%", W - 116, y, 11.5f, Fade(kGrey, k), DWRITE_FONT_WEIGHT_NORMAL, 40);
            const D2D1_POINT_2F rb = At(d, W - 64, y), mb = At(d, W - 34, y);
            const float lit = i == 2 ? std::max(pinK, asking) : 0.0f;
            d.Circle(rb, 12 * d.s, Fade(kFaint, k * (1 - lit)));
            d.Circle(rb, 12 * d.s, Fade(d.accent, 0.85f * k * lit));
            const int where = i == 2 && steamPin >= 0 ? steamPin : mainOut;
            Glyph(d, outs[size_t(where)].g, rb, 11, Fade(kWhite, k));
            d.Circle(mb, 12 * d.s, Fade(kFaint, k));
            Glyph(d, L"\xE767", mb, 11, Fade(kWhite, k));
            if (i == 2) steamBtn = rb;
        }
        // One line at the bottom says what just happened (as a switch does today).
        const auto say = [&](double at, const wchar_t* what) {
            if (t < at || t > at + 1.7) return;
            Label(d, what, W * 0.5f, H - 13, 11, Fade(kGrey, Ease(float((t - at) / 0.2)) * Ease(float((at + 1.7 - t) / 0.2))), DWRITE_FONT_WEIGHT_NORMAL,
                  300, DWRITE_TEXT_ALIGNMENT_CENTER);
        };
        if (three) {
            say(pick, L"Steam plays on Monitor");
        } else {
            say(steamOut, L"Steam plays on Speaker");
            say(mainSpk, L"Output: Speaker");
            say(mainBuds, L"Output: Buds3 Pro");
            say(steamBack, L"Steam follows the main output");
        }
        // Under the island, for the GIF only: what each device is playing.
        {
            const int n = int(outs.size());
            const float cw = three ? 122.0f : 180.0f, gap = 10, left = W * 0.5f - (cw * n + gap * (n - 1)) * 0.5f, top = H + 26;
            for (int i = 0; i < n; ++i) {
                const float l = left + i * (cw + gap);
                d.RoundRect(Rect(d, l, top, l + cw, top + 64), 12 * d.s, D2D1::ColorF(0.10f, 0.12f, 0.16f, 0.75f * a));
                Glyph(d, outs[i].g, At(d, l + 17, top + 17), 12, Fade(kGrey, a));
                Label(d, outs[i].name, l + 31, top + 17, 11, Fade(kGrey, a), DWRITE_FONT_WEIGHT_NORMAL, 90);
                float ix = l + 12;
                bool any = false;
                for (int j = 0; j < 3; ++j) {
                    if ((j == 2 && steamPin >= 0 ? steamPin : mainOut) != i) continue;
                    AppTile(d, Rect(d, ix, top + 33, ix + 20, top + 53), apps[j].tile, Fade(apps[j].col, a));
                    ix += 25;
                    any = true;
                }
                for (int k = 0; k < 5 && any; ++k) {
                    const float h = 3 + 6 * float(std::fabs(std::sin(t * (6 + k) + k * 1.9 + i)));
                    d.RoundRect(Rect(d, l + cw - 34 + k * 5, top + 43 - h, l + cw - 31.5f + k * 5, top + 43 + h), 1 * d.s, Fade(kWhite, 0.75f * a));
                }
                if (!any) Label(d, L"quiet", l + 12, top + 43, 11, Fade(kGrey, 0.6f * a), DWRITE_FONT_WEIGHT_NORMAL, 80);
            }
        }
        // The pointer.
        std::vector<std::pair<double, D2D1_POINT_2F>> stops = {{0.6, At(d, W * 0.72f, H + 14)}};
        if (three) stops.insert(stops.end(), {{ask, steamBtn}, {pick, chipAt[2]}});
        else stops.insert(stops.end(), {{steamOut, steamBtn}, {mainSpk, chipAt[0]}, {mainBuds, chipAt[1]}, {steamBack, steamBtn}});
        D2D1_POINT_2F mouse = stops[0].second;
        double click = -1;
        for (size_t i = 1; i < stops.size(); ++i) {
            const float k = Ease(float((t - (stops[i].first - 0.75)) / 0.6));
            mouse = D2D1::Point2F(Lerp(mouse.x, stops[i].second.x, k), Lerp(mouse.y, stops[i].second.y, k));
            if (t >= stops[i].first) click = t - stops[i].first;
        }
        if (a > 0.5f) {
            Ripple(d, mouse, click);
            d.Cursor(mouse, click >= 0 && click < 0.12);
        }
    };
    return f;
}

// ── 5c. Touchpad gestures ───────────────────────────────────────────────────────────────────────────────────────
// A touchpad beside the island, for the GIF only. Its true proportions (a precision touchpad reports where each finger
// is). `zones`: the two edge strips, 10% each. Fingers in pad units (0..1).
void Touchpad(const Draw& d, float top, float a, bool zones, int litZone, const std::vector<D2D1_POINT_2F>& fingers, float fa, const wchar_t* note) {
    const float W = PillW(d), pw = 165, ph = 104, l = W * 0.5f + 212;
    d.RoundRect(Rect(d, l, top, l + pw, top + ph), 10 * d.s, D2D1::ColorF(0.30f, 0.34f, 0.41f, 0.95f * a));
    if (zones) {
        for (int i = 0; i < 2; ++i) {
            const float x = i ? l + pw - 22 : l + 3;
            d.RoundRect(Rect(d, x, top + 3, x + 19, top + ph - 3), 8 * d.s, litZone == i ? Fade(d.accent, 0.55f * a) : D2D1::ColorF(1, 1, 1, 0.07f * a));
            Glyph(d, i ? L"\xE767" : L"\xE706", At(d, x + 9.5f, top + ph + 12), 11, Fade(kGrey, a));
        }
    }
    for (const auto& f : fingers) {
        const D2D1_POINT_2F p = At(d, l + pw * f.x, top + ph * f.y);
        d.Circle(p, 9 * d.s, D2D1::ColorF(1, 1, 1, 0.35f * a * fa));
        d.Ring(p, 9 * d.s, 1.5f * d.s, D2D1::ColorF(1, 1, 1, 0.8f * a * fa));
    }
    Label(d, note, l + pw * 0.5f, top + ph + (zones ? 34 : 14), 11.5f, D2D1::ColorF(1, 1, 1, 0.75f * a), DWRITE_FONT_WEIGHT_NORMAL, 200, DWRITE_TEXT_ALIGNMENT_CENTER);
}

// Slides what is inside the box (the cover and the words) by dx logical px and fades it, over the island's own body.
void SlideContent(Canvas& c, const Draw& d, D2D1_RECT_F box, float dx, float alpha) {
    GdiFlush();
    const std::vector<uint8_t> was(c.bits, c.bits + size_t(c.w) * c.h * 4);
    ClearInside(c, d.pill, d.radius, box.left, box.right, box.top, box.bottom);
    GdiFlush();
    const int shift = int(std::lround(dx * d.s));
    for (int y = std::max(0, int(box.top)); y < std::min(c.h, int(box.bottom)); ++y) {
        for (int x = std::max(0, int(box.left)); x < std::min(c.w, int(box.right)); ++x) {
            const int from = x - shift;
            if (from < int(box.left) || from >= int(box.right)) continue;
            const float edge = std::min(1.0f, std::min(x - box.left, box.right - x) / (16 * d.s));
            uint8_t* px = c.bits + (size_t(y) * c.w + x) * 4;
            const uint8_t* src = was.data() + (size_t(y) * c.w + from) * 4;
            for (int k = 0; k < 4; ++k) px[k] = uint8_t(px[k] + (src[k] - px[k]) * alpha * edge + 0.5f);
        }
    }
}

const wchar_t* const kSwipeTitles[] = {L"Paper Lanterns", L"Midnight Train", L"Golden Hour"};
const wchar_t* const kSwipeArtists[] = {L"The Night Shift", L"The Night Shift", L"Kavi & the Coast"};

// The two-finger swipe, with the island open: on the player the song slides away under the fingers; on any other
// page the page stays and a small line says what plays now.
Frame SwipeFrame(double t) {
    Frame f;
    const double s1 = 1.3, s2 = 3.3, page = 5.0, s3 = 6.1, half = 0.2;
    const int song = t < s1 + half ? 1 : t < s2 + half ? 2 : t < s3 + half ? 1 : 2;
    f.state = Track2(30000 + t * 1000.0, kSwipeTitles[song], kSwipeArtists[song], song);
    f.expanded = true;
    const Settings st = GetSettingsCopy();
    const bool player = t < page;
    f.kind = player ? IslandKind::Media : IslandKind::Idle;
    f.idleTab = player ? MediaTabIndex(st) : 1;
    Track tw{{{0, MediaLayout::kExpandedWidth}, {page, 380}}}, th{{{0, MediaLayout::kExpandedHeight}, {page, 184}}};
    f.width = tw.At(t);
    f.height = th.At(t);
    f.erase = [=](Canvas& c, const Draw& d) {
        for (int i = 0; i < 2; ++i) {
            const double at = i ? s2 : s1;
            const float dir = i ? 1.0f : -1.0f;
            if (t < at || t > at + 2.4 * half) continue;
            const bool out = t < at + half;
            const float k = Ease(float(out ? (t - at) / half : (t - at - half) / (1.4 * half)));
            SlideContent(c, d, Rect(d, 8, 8, PillW(d) - 62, 96), out ? dir * 130 * k : -dir * 130 * (1 - k), out ? 1 - k : k);
        }
    };
    f.paint = [=](Draw& d) {
        const float W = PillW(d), H = PillH(d);
        // Other pages: what plays now, for 1.8 s.
        const float say = Ease(float((t - s3 - half) / 0.2)) * Ease(float((s3 + 2.0 - t) / 0.2));
        if (say > 0.01f) {
            const std::wstring name = std::wstring(kSwipeTitles[2]) + L" \u00b7 " + kSwipeArtists[2];
            auto font = d.Font(11.5f, DWRITE_FONT_WEIGHT_SEMI_BOLD);
            const float w = d.TextWidth(name, font.Get()) / d.s + 66, l = W * 0.5f - w * 0.5f, y = H - 8 - 28 + 10 * (1 - say);
            d.RoundRect(Rect(d, l, y, l + w, y + 28), 14 * d.s, D2D1::ColorF(0.17f, 0.17f, 0.18f, 0.98f * say));
            DrawCover(d, MakeCover(2), Rect(d, l + 4, y + 4, l + 24, y + 24), 10 * d.s, say);
            Label(d, name, l + 32, y + 14, 11.5f, Fade(kWhite, say), DWRITE_FONT_WEIGHT_SEMI_BOLD, w);
            Glyph(d, L"\xE893", At(d, l + w - 17, y + 14), 10, Fade(kWhite, say));
        }
        // The fingers.
        std::vector<D2D1_POINT_2F> fingers;
        float fa = 0;
        const wchar_t* note = L"";
        for (int i = 0; i < 3; ++i) {
            const double at = i == 0 ? s1 : i == 1 ? s2 : s3;
            if (t < at - 0.35 || t > at + 0.45) continue;
            const float k = Ease(float((t - at + 0.2) / 0.45)), x = i == 1 ? 0.32f + 0.36f * k : 0.68f - 0.36f * k;
            fingers = {{x - 0.07f, 0.48f}, {x + 0.07f, 0.42f}};
            fa = Ease(float((t - at + 0.35) / 0.12)) * Ease(float((at + 0.45 - t) / 0.12));
        }
        for (int i = 0; i < 3; ++i) {
            const double at = i == 0 ? s1 : i == 1 ? s2 : s3;
            if (t >= at - 0.35 && t < at + 1.2) note = i == 1 ? L"two fingers \u2192 previous" : L"two fingers \u2190 next";
        }
        Touchpad(d, 36, 1, false, -1, fingers, fa, note);
        d.Cursor(At(d, 232, 74), false);
    };
    return f;
}

// One finger on the very edge of the touchpad: left edge = brightness, right edge = volume (the PC's, not an app's).
Frame EdgeFrame(double t) {
    Frame f;
    const double shut = 6.9, vol2 = 8.2;
    // value(t): keyed, eased between keys.
    const auto keyed = [](double t, const std::vector<std::pair<double, float>>& k) {
        float v = k[0].second;
        for (size_t i = 1; i < k.size(); ++i) v = Lerp(v, k[i].second, Ease(float((t - k[i - 1].first) / (k[i].first - k[i - 1].first))));
        return v;
    };
    const float bright = keyed(t, {{1.2, 80}, {2.2, 30}, {2.5, 30}, {3.2, 65}});
    const float volume = keyed(t, {{4.4, 38}, {5.4, 72}, {vol2, 72}, {vol2 + 1.1, 25}});
    const bool open = t < shut, pillVol = t >= vol2 && t < vol2 + 2.3;
    f.state = Track2(30000 + t * 1000.0, kSwipeTitles[1], kSwipeArtists[1], 1);
    f.kind = pillVol ? IslandKind::Volume : IslandKind::Media;
    f.expanded = open;
    f.idleTab = MediaTabIndex(GetSettingsCopy());
    Track tw{{{0, MediaLayout::kExpandedWidth}, {shut, 150}, {vol2, 300}, {vol2 + 2.3, 150}}};
    Track th{{{0, MediaLayout::kExpandedHeight}, {shut, 44}, {vol2, 54}, {vol2 + 2.3, 44}}};
    f.width = tw.At(t);
    f.height = th.At(t);
    if (f.height > 80) f.expanded = true;
    f.state.volume.active = pillVol;
    f.state.volume.percent = int(std::lround(volume));
    f.state.volume.displayPercent = volume;
    f.state.volume.deviceName = L"Buds3 Pro";
    f.state.volume.expiresAt = 1e12;
    f.paint = [=](Draw& d) {
        const float W = PillW(d), H = PillH(d);
        // The level, a capsule that slides in from the island's own edge on the side you touch.
        const auto capsule = [&](bool right, float v, double from, double to) {
            const float k = Ease(float((t - from) / 0.2)) * Ease(float((to - t) / 0.22));
            if (k < 0.01f || H < 130) return;
            const float w = 32, h = H - 44, x = right ? W - (w + 4) * k + (1 - k) * 4 : 6 * k - w * (1 - k), y = 22;
            d.rt->PushAxisAlignedClip(Rect(d, 1, 1, W - 1, H - 1), D2D1_ANTIALIAS_MODE_PER_PRIMITIVE);
            d.RoundRect(Rect(d, x - 2, y - 2, x + w + 2, y + h + 2), 18 * d.s, D2D1::ColorF(0.03f, 0.03f, 0.035f, 0.9f * k));
            d.RoundRect(Rect(d, x, y, x + w, y + h), 16 * d.s, D2D1::ColorF(0.23f, 0.23f, 0.25f, k));
            const float fy = y + h * (1 - v / 100);
            d.rt->PushAxisAlignedClip(Rect(d, x, fy, x + w, y + h), D2D1_ANTIALIAS_MODE_PER_PRIMITIVE);
            d.RoundRect(Rect(d, x, y, x + w, y + h), 16 * d.s, D2D1::ColorF(0.96f, 0.96f, 0.97f, k));
            d.rt->PopAxisAlignedClip();
            const D2D1_COLOR_F dark = D2D1::ColorF(0.1f, 0.1f, 0.12f, k);
            Label(d, std::to_wstring(int(std::lround(v))), x + w * 0.5f, y + 15, 11.5f, fy < y + 10 ? dark : Fade(kWhite, k), DWRITE_FONT_WEIGHT_SEMI_BOLD, 40,
                  DWRITE_TEXT_ALIGNMENT_CENTER);
            Glyph(d, right ? (v < 1 ? L"\xE74F" : L"\xE767") : L"\xE706", At(d, x + w * 0.5f, y + h - 16), 13, fy < y + h - 18 ? dark : Fade(kWhite, k));
            d.rt->PopAxisAlignedClip();
        };
        capsule(false, bright, 1.1, 4.1);
        capsule(true, volume, 4.3, 6.4);
        // The finger follows the level: up is more, down is less.
        std::vector<D2D1_POINT_2F> fingers;
        float fa = 0;
        int zone = -1;
        const auto finger = [&](double a, double b, int side, float y) {
            if (t < a || t > b) return;
            fa = Ease(float((t - a) / 0.15)) * Ease(float((b - t) / 0.15));
            fingers = {{side ? 0.935f : 0.065f, y}};
            zone = side;
        };
        finger(0.9, 3.5, 0, 0.5f - (bright - 55) / 90.0f);
        finger(4.1, 5.8, 1, 0.5f - (volume - 55) / 90.0f);
        finger(vol2 - 0.3, vol2 + 1.5, 1, 0.5f - (volume - 48) / 90.0f);
        Touchpad(d, 36, 1, true, zone, fingers, fa,
                 zone == 0 ? L"left edge: brightness" : zone == 1 ? L"right edge: volume" : L"one finger, up or down");
        // The pointer rests on the island and stays still while the finger slides; it leaves, and the island closes.
        const float away = Ease(float((t - shut + 0.45) / 0.35)) * (1 - Ease(float((t - vol2 + 0.75) / 0.4)));
        const float cx = W * 0.5f + (t < shut + 0.5 ? 42 : 20), cy = t < shut + 0.5 ? 74.0f : 24.0f;
        d.Cursor(At(d, cx, cy + (230 - cy) * away), false);
    };
    return f;
}

// ── 6. Helpers: pause on lock, Keep awake, internet lost / back ─────────────────────────────────────────────────
Frame HelpersFrame(double t) {
    Frame f;
    const double lockAt = 0.9, unlockAt = 2.4, awakeAt = 4.4, netAt = 7.0, backAt = 8.5, endAt = 9.8;
    const bool music = t < awakeAt - 0.4;
    const bool paused = t >= lockAt && t < unlockAt + 0.1;
    f.state = music ? Song(16000 + std::min(t, lockAt) * 1000.0 + std::max(0.0, t - unlockAt - 0.1) * 1000.0) : IdleState();
    if (paused) f.state.media.playing = false;
    if (!music) f.kind = IslandKind::Idle;
    f.lyricsPill = true;
    float w = 0, h = 0;
    std::wstring line1, line2;
    int icon = 0;  // 1 play, 2 cup, 3 wifi off, 4 wifi ok
    if (t >= unlockAt && t < unlockAt + 1.4) { w = 330; h = 44; line1 = L"Welcome back · music resumed"; line2 = L"paused while the PC was locked"; icon = 1; }
    else if (t >= awakeAt && t < awakeAt + 1.5) { w = 300; h = 44; line1 = L"Keep awake · 1 hour"; line2 = L"the PC won't sleep until 11:42"; icon = 2; }
    else if (t >= netAt && t < backAt) { w = 330; h = 44; line1 = L"Internet lost"; line2 = L"Wi-Fi is connected, but nothing gets through"; icon = 3; }
    else if (t >= backAt && t < endAt) { w = 300; h = 44; line1 = L"Back online"; line2 = L"offline for 42 s"; icon = 4; }
    const bool pill = w > 0;
    // Size: the spring between the base pill and the message.
    const float baseW = music ? kCollapsedLyricsWidth : 0.0f;
    Track tw{{{0, kCollapsedLyricsWidth}, {unlockAt, 330}, {unlockAt + 1.4, kCollapsedLyricsWidth}, {awakeAt - 0.4, 190}, {awakeAt, 300},
              {awakeAt + 1.5, 196}, {netAt, 330}, {backAt, 300}, {endAt, 190}}};
    Track th{{{0, 44}, {awakeAt - 0.4, 36}, {awakeAt, 44}, {awakeAt + 1.5, 36}, {netAt, 44}, {endAt, 36}}};
    f.width = tw.At(t);
    f.height = th.At(t);
    (void)baseW;
    const bool awakeGlyph = t >= awakeAt + 1.5;
    f.erase = [=](Canvas& c, const Draw& d) {
        if (pill) ClearInside(c, d.pill, d.radius);
        else if (awakeGlyph && !music) ClearInside(c, d.pill, d.radius, -1e9f, d.pill.left + 26 * d.s);
    };
    f.paint = [=](Draw& d) {
        const float W = PillW(d), H = PillH(d);
        if (pill && W > 200) {
            const D2D1_POINT_2F ic = At(d, 24, H * 0.5f);
            const D2D1_COLOR_F tint = icon == 3 ? kRed : icon == 4 ? kGreen : icon == 2 ? kAmber : kWhite;
            if (icon == 1) Glyph(d, L"\xE768", ic, 13, kWhite);
            if (icon == 2) Cup(d, ic, 18, kAmber, t);
            if (icon == 3 || icon == 4) Wifi(d, ic, 14, tint, icon == 3);
            Label(d, line1, 44, H * 0.5f - 7, 13, icon >= 3 ? tint : kWhite, DWRITE_FONT_WEIGHT_SEMI_BOLD, W - 60);
            Label(d, line2, 44, H * 0.5f + 8, 11, kGrey, DWRITE_FONT_WEIGHT_NORMAL, W - 60);
        } else if (awakeGlyph && !music) {
            Cup(d, At(d, 15, H * 0.5f + 1), 13, kAmber, t);
        }
        // Lock screen while locked.
        const float lockA = Clamp(float((t - lockAt) / 0.2), 0.0f, 1.0f) * (1 - Clamp(float((t - unlockAt) / 0.25), 0.0f, 1.0f));
        LockScreen(d, lockA, L"meanwhile the island has paused Spotify; it plays again when you unlock");
        if (t > lockAt - 0.55 && t < lockAt + 0.1) {
            const float cx = (d.pill.left + d.pill.right) * 0.5f;
            float x = cx - 50 * d.s;
            x += KeyCap(d, L"Win", x, d.pill.bottom + 40 * d.s) + 8 * d.s;
            Label(d, L"+", (x - d.pill.left) / d.s + 4, (d.pill.bottom + 40 * d.s - d.pill.top) / d.s, 14, kWhite, DWRITE_FONT_WEIGHT_SEMI_BOLD, 20);
            KeyCap(d, L"L", x + 22 * d.s, d.pill.bottom + 40 * d.s);
        }
        if (t >= awakeAt - 0.9 && t < awakeAt) {
            Label(d, L"(Keep awake · 1 h, picked in Quick settings)", W * 0.5f, H + 22, 11.5f, D2D1::ColorF(1, 1, 1, 0.7f),
                  DWRITE_FONT_WEIGHT_NORMAL, 400, DWRITE_TEXT_ALIGNMENT_CENTER);
        }
    };
    return f;
}

// ── 7. Quick settings ───────────────────────────────────────────────────────────────────────────────────────────
Frame QuickFrame(double t) {
    Frame f;
    const double openAt = 0.7, awakeAt = 1.7, dragA = 2.5, dragB = 3.3, themeAt = 4.3, statusAt = 5.6, closeAt = 8.0;
    f.state = Song(22000 + t * 1000.0);
    f.lyricsPill = true;
    // Real settings changes, applied as the pointer makes them: transparency, then the Nord theme.
    const int opacity = t < dragA ? 96 : int(std::lround(Lerp(96, 45, Ease(float((t - dragA) / (dragB - dragA))))));
    const int theme = t < themeAt ? 0 : 3;  // Nord
    f.before = [opacity, theme](double, double) {
        if (g_hostValues[L"PillOpacityOverride"] != opacity || g_hostValues[kThemeValueName] != theme) {
            g_hostValues[L"PillOpacityOverride"] = opacity;
            g_hostValues[kThemeValueName] = theme;
            LoadSettings();
        }
    };
    const bool open = t >= openAt && t < closeAt;
    Track tw{{{0, kCollapsedLyricsWidth}, {openAt, 380}, {closeAt, kCollapsedLyricsWidth}}};
    Track th{{{0, 44}, {openAt, 300}, {closeAt, 44}}};
    f.width = tw.At(t);
    f.height = th.At(t);
    f.expanded = f.height > 70;
    f.kind = f.expanded ? IslandKind::Idle : IslandKind::Media;
    f.idleTab = 0;
    f.erase = [=](Canvas& c, const Draw& d) {
        if (f.expanded) ClearInside(c, d.pill, d.radius);
    };
    f.paint = [=](Draw& d) {
        const float W = PillW(d), H = PillH(d);
        const Settings s = GetSettingsCopy();
        const D2D1_COLOR_F fg = Fade(s.textPrimaryColor, 0.97f), sec = Fade(s.textSecondaryColor, 0.9f);
        const D2D1_COLOR_F lift = D2D1::ColorF(1, 1, 1, 0.085f);
        D2D1_POINT_2F mouse = At(d, 230, 30);
        D2D1_POINT_2F awakeTile{}, sliderKnob{}, slateSwatch{};
        double click = -1;
        if (W > 330 && H > 250) {
            const float a = Ease(Clamp(float((t - openAt - 0.25) / 0.25), 0.0f, 1.0f)) * (1 - Ease(Clamp(float((t - closeAt + 0.15) / 0.15), 0.0f, 1.0f)));
            Label(d, L"Quick settings", 22, 22, 15, Fade(fg, a), DWRITE_FONT_WEIGHT_SEMI_BOLD);
            Glyph(d, L"\xE713", At(d, W - 112, 22), 11, Fade(sec, a));
            Label(d, L"All settings ›", W - 24, 22, 12, Fade(sec, a), DWRITE_FONT_WEIGHT_NORMAL, 100, DWRITE_TEXT_ALIGNMENT_TRAILING);
            // Tiles.
            struct Tile { const wchar_t* g; const wchar_t* name; const wchar_t* state; bool on; };
            const bool awake = t >= awakeAt;
            const Tile tiles[] = {{L"\xE720", L"Microphone", L"On", true},        {L"\xE708", L"Focus", L"Off", false},
                                  {L"\xE718", L"Pin open", L"Off", false},         {L"\xE8D2", L"Lyrics on pill", L"On", true},
                                  {L"\xE8B0", L"Open on hover", L"On", true},      {nullptr, L"Keep awake", awake ? L"1 hour" : L"Off", awake}};
            const float tw0 = (W - 44 - 16) / 3.0f;
            for (int i = 0; i < 6; ++i) {
                const float x = 22 + (i % 3) * (tw0 + 8), y = 42 + (i / 3) * 56;
                const D2D1_RECT_F r = Rect(d, x, y, x + tw0, y + 48);
                const Tile& tl = tiles[i];
                d.RoundRect(r, 12 * d.s, tl.on ? Fade(d.accent, 0.88f * a) : Fade(lift, a));
                const D2D1_POINT_2F ic = At(d, x + 18, y + 16);
                if (tl.g) Glyph(d, tl.g, ic, 12, Fade(fg, a));
                else Cup(d, ic, 14, Fade(fg, a), t);
                Label(d, tl.name, x + 10, y + 32, 11.5f, Fade(fg, a), DWRITE_FONT_WEIGHT_SEMI_BOLD, tw0 - 14);
                Label(d, tl.state, x + tw0 - 10, y + 16, 10.5f, Fade(tl.on ? fg : sec, a * 0.85f), DWRITE_FONT_WEIGHT_NORMAL, 60,
                      DWRITE_TEXT_ALIGNMENT_TRAILING);
                if (i == 5) awakeTile = At(d, x + tw0 * 0.5f, y + 24);
            }
            // Theme.
            Label(d, L"Theme", 22, 168, 12, Fade(sec, a), DWRITE_FONT_WEIGHT_NORMAL);
            for (int i = 0; i < 7; ++i) {
                const D2D1_POINT_2F c = At(d, 120 + i * 30, 168);
                d.Circle(c, 10 * d.s, Fade(ColorFromHex(kThemePalettes[i].bg, D2D1::ColorF(0, 0, 0)), a));
                d.Ring(c, 10 * d.s, 1 * d.s, Fade(ColorFromHex(kThemePalettes[i].border, D2D1::ColorF(0, 0, 0)), a));
                if (i == theme) d.Ring(c, 13.5f * d.s, 2 * d.s, Fade(fg, a));
                if (i == 3) slateSwatch = c;
            }
            // Transparency.
            Label(d, L"Transparency", 22, 198, 12, Fade(sec, a), DWRITE_FONT_WEIGHT_NORMAL);
            const float x0 = 120, x1 = W - 70;
            const float k = (opacity - 35) / 65.0f;
            d.RoundRect(Rect(d, x0, 196, x1, 200), 2 * d.s, Fade(lift, a * 1.5f));
            d.RoundRect(Rect(d, x0, 196, x0 + (x1 - x0) * k, 200), 2 * d.s, Fade(fg, 0.9f * a));
            sliderKnob = At(d, x0 + (x1 - x0) * k, 198);
            d.Circle(sliderKnob, 7 * d.s, Fade(fg, a));
            Label(d, std::to_wstring(opacity) + L"%", W - 24, 198, 11.5f, Fade(sec, a), DWRITE_FONT_WEIGHT_NORMAL, 50, DWRITE_TEXT_ALIGNMENT_TRAILING);
            // Shape: three mini islands.
            Label(d, L"Shape", 22, 228, 12, Fade(sec, a), DWRITE_FONT_WEIGHT_NORMAL);
            const wchar_t* shapes[] = {L"Pill", L"Windows 11", L"Notch"};
            for (int i = 0; i < 3; ++i) {
                const float x = 120 + i * 78;
                const D2D1_RECT_F card = Rect(d, x, 216, x + 70, 242);
                d.RoundRect(card, 8 * d.s, i == 0 ? Fade(d.accent, 0.25f * a) : Fade(lift, a));
                const D2D1_RECT_F mini = Rect(d, x + 20, 222, x + 50, 230);
                const float rad = i == 0 ? 4 * d.s : i == 1 ? 2 * d.s : 0;
                d.RoundRect(mini, rad, Fade(fg, 0.85f * a));
                Label(d, shapes[i], x + 35, 236, 9.5f, Fade(sec, a), DWRITE_FONT_WEIGHT_NORMAL, 70, DWRITE_TEXT_ALIGNMENT_CENTER);
            }
            // Status.
            const bool problem = t >= statusAt;
            const D2D1_RECT_F st = Rect(d, 22, 254, W - 22, 282);
            d.RoundRect(st, 10 * d.s, Fade(lift, a));
            d.Circle(At(d, 38, 268), 4.5f * d.s, Fade(problem ? kAmber : kGreen, a));
            Label(d, problem ? L"Notifications: Windows permission is off" : L"Everything's working", 50, 268, 12,
                  Fade(fg, a), DWRITE_FONT_WEIGHT_SEMI_BOLD, W - 190);
            Label(d, problem ? L"Fix ›" : L"Copy diagnostics", W - 34, 268, 11.5f, Fade(problem ? kAmber : sec, a), DWRITE_FONT_WEIGHT_NORMAL,
                  140, DWRITE_TEXT_ALIGNMENT_TRAILING);
            // The pointer.
            const auto lerpP = [](D2D1_POINT_2F p, D2D1_POINT_2F q, float kk) { return D2D1::Point2F(Lerp(p.x, q.x, kk), Lerp(p.y, q.y, kk)); };
            const D2D1_POINT_2F knobStart = At(d, x0 + (x1 - x0) * (96 - 35) / 65.0f, 198);
            if (t < awakeAt) mouse = lerpP(At(d, W * 0.6f, 20), awakeTile, Ease(float((t - openAt - 0.3) / 0.6))), click = t - awakeAt;
            else if (t < dragA) mouse = lerpP(awakeTile, knobStart, Ease(float((t - awakeAt - 0.2) / 0.5))), click = t - awakeAt;
            else if (t < dragB) mouse = sliderKnob;
            else if (t < themeAt) mouse = lerpP(sliderKnob, slateSwatch, Ease(float((t - dragB - 0.2) / 0.6))), click = t - themeAt;
            else if (t < statusAt + 0.5) mouse = slateSwatch, click = t - themeAt;
            else mouse = lerpP(slateSwatch, At(d, W - 50, 268), Ease(float((t - statusAt - 0.5) / 0.6)));
            if (a > 0.3f) {
                Ripple(d, mouse, click);
                d.Cursor(mouse, (t >= dragA && t < dragB) || (click >= 0 && click < 0.12));
            }
        }
        if (t < openAt + 0.1) {  // the right-click that opens it
            const D2D1_POINT_2F p = At(d, PillW(d) * 0.55f, 26);
            Ripple(d, p, t - (openAt - 0.15));
            d.Cursor(p, t > openAt - 0.15);
            if (t > 0.1) Label(d, L"right-click", PillW(d) * 0.55f + 22, 52, 11, D2D1::ColorF(1, 1, 1, 0.7f), DWRITE_FONT_WEIGHT_NORMAL, 100);
        }
    };
    return f;
}

// ── 7b. Quick settings with everything the old right-click menu had, on one scrolling page ──────────────────────
// The first screen is today's page; the rest follows under it, in sections.
// An arc of `part` of a full turn, clockwise from the top.
void Arc(const Draw& d, D2D1_POINT_2F c, float r, float part, float width, D2D1_COLOR_F col) {
    part = Clamp(part, 0.0f, 0.999f);
    if (part < 0.002f) return;
    ComPtr<ID2D1PathGeometry> g;
    d.c.factory->CreatePathGeometry(g.GetAddressOf());
    ComPtr<ID2D1GeometrySink> sink;
    g->Open(sink.GetAddressOf());
    const float a = part * 2 * kPi;
    sink->BeginFigure(D2D1::Point2F(c.x, c.y - r), D2D1_FIGURE_BEGIN_HOLLOW);
    sink->AddArc(D2D1::ArcSegment(D2D1::Point2F(c.x + r * std::sin(a), c.y - r * std::cos(a)), D2D1::SizeF(r, r), 0,
                                  D2D1_SWEEP_DIRECTION_CLOCKWISE, part > 0.5f ? D2D1_ARC_SIZE_LARGE : D2D1_ARC_SIZE_SMALL));
    sink->EndFigure(D2D1_FIGURE_END_OPEN);
    sink->Close();
    d.rt->DrawGeometry(g.Get(), d.Brush(col).Get(), width);
}

Frame QuickAllFrame(double t) {
    Frame f;
    const double openAt = 0.6, timerAt = 3.2, lyricsAt = 5.9, assistAt = 6.9, lockAt = 9.4, dragA = 12.0, dragB = 12.9, ringAt = 16.8, closeAt = 18.8;
    f.state = Song(22000 + t * 1000.0);
    f.lyricsPill = true;
    Track tw{{{0, kCollapsedLyricsWidth}, {openAt, 380}, {closeAt, kCollapsedLyricsWidth}}};
    Track th{{{0, 44}, {openAt, 300}, {closeAt, 44}}};
    f.width = tw.At(t);
    f.height = th.At(t);
    f.expanded = f.height > 70;
    f.kind = f.expanded ? IslandKind::Idle : IslandKind::Media;
    f.idleTab = 0;
    // The wheel, in eased runs: to the island tiles and timers, the lyrics, the File Tray, the phone.
    const auto run = [t](double a, double b, float by) { return by * Ease(Clamp(float((t - a) / (b - a)), 0.0f, 1.0f)); };
    const float contentH = 1314.0f, viewBottom = 296.0f, maxScroll = contentH - viewBottom;
    const float scroll = run(1.7, 2.4, 212) + run(4.5, 5.2, 278) + run(10.6, 11.2, 168) + run(13.6, 14.3, 218) + run(15.3, 15.9, maxScroll - 876.0f);
    f.erase = [=](Canvas& c, const Draw& d) {
        if (f.expanded) ClearInside(c, d.pill, d.radius);
    };
    f.paint = [=](Draw& d) {
        const float W = PillW(d), H = PillH(d);
        if (t < openAt + 0.1) {  // the right-click that opens it
            const D2D1_POINT_2F p = At(d, W * 0.55f, 26);
            Ripple(d, p, t - (openAt - 0.15));
            d.Cursor(p, t > openAt - 0.15);
            Label(d, L"right-click", W * 0.55f + 22, 52, 11, D2D1::ColorF(1, 1, 1, 0.7f), DWRITE_FONT_WEIGHT_NORMAL, 100);
        }
        if (W <= 330 || H <= 250) return;
        const float open = Ease(Clamp(float((t - openAt - 0.25) / 0.25), 0.0f, 1.0f)) * (1 - Ease(Clamp(float((t - closeAt + 0.15) / 0.15), 0.0f, 1.0f)));
        Label(d, L"Quick settings", 22, 22, 15, Fade(kWhite, open), DWRITE_FONT_WEIGHT_SEMI_BOLD);
        Glyph(d, L"\xE713", At(d, W - 112, 22), 11, Fade(kGrey, open));
        Label(d, L"All settings ›", W - 24, 22, 12, Fade(kGrey, open), DWRITE_FONT_WEIGHT_NORMAL, 100, DWRITE_TEXT_ALIGNMENT_TRAILING);

        const float top = 38.0f;
        // Both ends of the view fade out, so it reads as a list that goes on.
        ComPtr<ID2D1LinearGradientBrush> fadeBrush;
        {
            const float span = viewBottom - top, up = Clamp(scroll / 20.0f, 0.0f, 1.0f), down = Clamp((maxScroll - scroll) / 20.0f, 0.0f, 1.0f);
            const D2D1_GRADIENT_STOP stops[] = {{0, D2D1::ColorF(1, 1, 1, 1 - up)}, {14 / span, D2D1::ColorF(1, 1, 1, 1)},
                                                {1 - 26 / span, D2D1::ColorF(1, 1, 1, 1)}, {1, D2D1::ColorF(1, 1, 1, 1 - down)}};
            ComPtr<ID2D1GradientStopCollection> sc;
            d.rt->CreateGradientStopCollection(stops, 4, sc.GetAddressOf());
            d.rt->CreateLinearGradientBrush(D2D1::LinearGradientBrushProperties(At(d, 0, top), At(d, 0, viewBottom)), sc.Get(), fadeBrush.GetAddressOf());
        }
        D2D1_LAYER_PARAMETERS lp = D2D1::LayerParameters(Rect(d, 8, top, W - 4, viewBottom));
        lp.opacityBrush = fadeBrush.Get();
        d.rt->PushLayer(lp, nullptr);
        const auto A = [&](float) { return open; };
        float lower = 0;  // how far the sections after Sync Assist sit below their own numbers
        const auto Y = [&](float y) { return y - scroll + lower; };
        const auto seen = [&](float y) { return Y(y) > top - 130 && Y(y) < viewBottom + 130; };
        const auto header = [&](const wchar_t* text, float y) {
            if (seen(y)) Label(d, text, 22, Y(y), 11.5f, Fade(d.accent, A(Y(y))), DWRITE_FONT_WEIGHT_SEMI_BOLD, 200);
        };
        // A button whose right edge is at `right`; returns its left edge.
        const auto button = [&](const std::wstring& name, float right, float y, bool on = false, float alpha = 1.0f, float pad = 22.0f) {
            const float a = A(Y(y)) * alpha;
            auto bf = d.Font(11.5f, DWRITE_FONT_WEIGHT_SEMI_BOLD);
            const float w = d.TextWidth(name, bf.Get()) / d.s + pad;
            const D2D1_RECT_F b = Rect(d, right - w, Y(y) - 11, right, Y(y) + 11);
            d.RoundRect(b, 11 * d.s, on ? Fade(d.accent, 0.88f * a) : Fade(kFaint, a * 1.3f));
            d.Text(name, b, bf.Get(), Fade(kWhite, a), DWRITE_TEXT_ALIGNMENT_CENTER);
            return right - w;
        };
        const auto flip = [&](double at) { return Ease(Clamp(float((t - at) / 0.2), 0.0f, 1.0f)); };
        // A picture tile like the ones on the first screen: icon, name, and its state in the corner.
        const auto tile = [&](const wchar_t* g, const wchar_t* name, const wchar_t* state, float x, float y, float w, float h, float on, float dim = 1.0f) {
            const D2D1_RECT_F r = Rect(d, x, Y(y), x + w, Y(y) + h);
            d.RoundRect(r, 12 * d.s, Fade(kFaint, open * dim));
            if (on > 0) d.RoundRect(r, 12 * d.s, Fade(d.accent, 0.88f * open * on));
            if (g) Glyph(d, g, At(d, x + 18, Y(y) + 16), 13, Fade(kWhite, open * dim));
            Label(d, name, x + 10, Y(y) + h - 15, 11.5f, Fade(kWhite, open * dim), DWRITE_FONT_WEIGHT_SEMI_BOLD, w - 14);
            Label(d, state, x + w - 10, Y(y) + 16, 10.5f, Fade(kGrey, open * dim), DWRITE_FONT_WEIGHT_NORMAL, w - 36, DWRITE_TEXT_ALIGNMENT_TRAILING);
            return At(d, x + w * 0.5f, Y(y) + h * 0.5f);
        };
        const auto card = [&](float x0, float y0, float x1, float y1) { d.RoundRect(Rect(d, x0, Y(y0), x1, Y(y1)), 12 * d.s, Fade(kFaint, open)); };
        const auto round = [&](const wchar_t* g, float x, float y, float r = 12.0f) {
            d.Circle(At(d, x, Y(y)), r * d.s, Fade(kFaint, open * 1.4f));
            Glyph(d, g, At(d, x, Y(y)), 11, Fade(kWhite, open));
            return At(d, x, Y(y));
        };
        const auto bar = [&](float x, float y, float w, float h, D2D1_COLOR_F c) { d.RoundRect(Rect(d, x, Y(y), x + w, Y(y) + h), h * 0.5f * d.s, Fade(c, open)); };

        // Today's page.
        struct Tile { const wchar_t* g; const wchar_t* name; const wchar_t* state; bool on; };
        const Tile tiles[] = {{L"\xE720", L"Microphone", L"On", true}, {L"\xE708", L"Focus", L"Off", false}, {L"\xE718", L"Pin open", L"Off", false},
                              {L"\xE8D2", L"Lyrics on pill", L"On", true}, {L"\xE8B0", L"Open on hover", L"On", true}, {nullptr, L"Keep awake", L"Off", false}};
        const float tw0 = (W - 44 - 16) / 3.0f;
        for (int i = 0; i < 6; ++i) {
            const float x = 22 + (i % 3) * (tw0 + 8), y = 42.0f + (i / 3) * 56;
            if (!seen(y + 24)) continue;
            const float a = A(Y(y + 24));
            const Tile& tl = tiles[i];
            d.RoundRect(Rect(d, x, Y(y), x + tw0, Y(y) + 48), 12 * d.s, tl.on ? Fade(d.accent, 0.88f * a) : Fade(kFaint, a));
            if (tl.g) Glyph(d, tl.g, At(d, x + 18, Y(y) + 16), 12, Fade(kWhite, a));
            else Cup(d, At(d, x + 18, Y(y) + 16), 14, Fade(kWhite, a), 0);
            Label(d, tl.name, x + 10, Y(y) + 32, 11.5f, Fade(kWhite, a), DWRITE_FONT_WEIGHT_SEMI_BOLD, tw0 - 14);
            Label(d, tl.state, x + tw0 - 10, Y(y) + 16, 10.5f, Fade(tl.on ? kWhite : kGrey, a * 0.85f), DWRITE_FONT_WEIGHT_NORMAL, 60, DWRITE_TEXT_ALIGNMENT_TRAILING);
        }
        if (seen(168)) {
            const float a = A(Y(168));
            Label(d, L"Theme", 22, Y(168), 12, Fade(kGrey, a));
            for (int i = 0; i < 8; ++i) {  // the seven themes, and your custom colours
                const D2D1_POINT_2F c = At(d, 120 + i * 30.0f, Y(168));
                if (i < 7) d.Circle(c, 10 * d.s, Fade(ColorFromHex(kThemePalettes[i].bg, D2D1::ColorF(0, 0, 0)), a));
                else Glyph(d, L"\xE790", c, 11, Fade(kWhite, a));
                d.Ring(c, 10 * d.s, 1 * d.s, i < 7 ? Fade(ColorFromHex(kThemePalettes[i].border, D2D1::ColorF(0, 0, 0)), a) : Fade(kGrey, 0.5f * a));
                if (i == 0) d.Ring(c, 13.5f * d.s, 2 * d.s, Fade(kWhite, a));
            }
        }
        if (seen(198)) {
            const float a = A(Y(198)), x0 = 120, x1 = W - 124, y = Y(198);
            Label(d, L"Transparency", 22, y, 12, Fade(kGrey, a));
            d.RoundRect(Rect(d, x0, y - 2, x1, y + 2), 2 * d.s, Fade(kWhite, 0.9f * a));
            d.Circle(At(d, x1, y), 7 * d.s, Fade(kWhite, a));
            Label(d, L"100%", W - 80, y, 11.5f, Fade(kGrey, a), DWRITE_FONT_WEIGHT_NORMAL, 50, DWRITE_TEXT_ALIGNMENT_TRAILING);
            button(L"Default", W - 22, 198, false, 1.0f, 14.0f);  // back to the theme's own
        }
        if (seen(229)) {
            const float a = A(Y(229));
            Label(d, L"Shape", 22, Y(229), 12, Fade(kGrey, a));
            const wchar_t* shapes[] = {L"Pill", L"Windows 11", L"Notch"};
            for (int i = 0; i < 3; ++i) {
                const float x = 120 + i * 78.0f, y = Y(216);
                d.RoundRect(Rect(d, x, y, x + 70, y + 26), 8 * d.s, i == 0 ? Fade(d.accent, 0.25f * a) : Fade(kFaint, a));
                d.RoundRect(Rect(d, x + 20, y + 6, x + 50, y + 14), i == 0 ? 4 * d.s : i == 1 ? 2 * d.s : 0, Fade(kWhite, 0.85f * a));
                Label(d, shapes[i], x + 35, y + 20, 9.5f, Fade(kGrey, a), DWRITE_FONT_WEIGHT_NORMAL, 70, DWRITE_TEXT_ALIGNMENT_CENTER);
            }
        }

        // Everything else the old menu had, as pictures.
        const float c1 = 22, c2 = c1 + tw0 + 8, c3 = c2 + tw0 + 8;
        header(L"Island", 268);
        tile(L"\xE7FC", L"Game overlay", L"Off", c1, 284, tw0, 48, 0);
        tile(L"\xED1A", L"Hide island", L"Ctrl+Alt+D", c2, 284, tw0, 48, 0);
        tile(L"\xE711", L"Dismiss alert", L"None", c3, 284, tw0, 48, 0, 0.45f);

        // Focus timer: dials, each filled to its minutes. The one running counts down, with pause and stop under it.
        header(L"Focus timer", 356);
        const bool running = t >= timerAt;
        D2D1_POINT_2F dial{};
        {
            struct Dial { const wchar_t* n; const wchar_t* name; float part; };
            const Dial dials[] = {{L"25", L"Focus", 25 / 60.0f}, {L"50", L"Long focus", 50 / 60.0f}, {L"5", L"Break", 5 / 60.0f}};
            for (int i = 0; i < 3; ++i) {
                const float cx = 22 + tw0 * 0.5f + i * (tw0 + 8);
                const D2D1_POINT_2F c = At(d, cx, Y(402));
                const bool on = i == 0 && running;
                const float dim = running && !on ? 0.45f : 1.0f;
                if (on) d.Circle(c, 25 * d.s, Fade(d.accent, 0.20f * open));
                d.Ring(c, 25 * d.s, 4 * d.s, Fade(kFaint, 1.5f * open * dim));
                const float part = on ? Lerp(dials[i].part, 0.997f, flip(timerAt)) : dials[i].part;
                Arc(d, c, 25 * d.s, part, 4 * d.s, Fade(d.accent, open * dim));
                std::wstring n = dials[i].n;
                if (on) {
                    const int left = 1500 - int(t - timerAt);
                    wchar_t m[16];
                    swprintf_s(m, L"%d:%02d", left / 60, left % 60);
                    n = m;
                }
                Label(d, n, cx, Y(402), on ? 12.5f : 17.0f, Fade(kWhite, open * dim), DWRITE_FONT_WEIGHT_SEMI_BOLD, 60, DWRITE_TEXT_ALIGNMENT_CENTER);
                if (on) round(L"\xE769", cx - 14, 443, 10), round(L"\xE71A", cx + 14, 443, 10);
                else Label(d, dials[i].name, cx, Y(443), 11, Fade(kGrey, open * dim), DWRITE_FONT_WEIGHT_NORMAL, 100, DWRITE_TEXT_ALIGNMENT_CENTER);
                if (i == 0) dial = c;
            }
        }

        header(L"Music source", 472);
        tile(L"\xE895", L"Automatic", L"On", c1, 488, tw0, 48, 1);
        tile(nullptr, L"Spotify", L"playing", c2, 488, tw0, 48, 0);
        AppTile(d, Rect(d, c2 + 9, Y(488) + 7, c2 + 27, Y(488) + 25), L"S", Fade(kSpotify, open));
        tile(nullptr, L"Chrome", L"", c3, 488, tw0, 48, 0);
        AppTile(d, Rect(d, c3 + 9, Y(488) + 7, c3 + 27, Y(488) + 25), L"C", Fade(kChrome, open));

        // Lyrics: each choice is a small picture of what it does.
        header(L"Lyrics", 558);
        const float half = (W - 44 - 8) / 2.0f, r2 = c1 + half + 8;
        const float inPlayer = flip(lyricsAt);
        D2D1_POINT_2F playerCard = At(d, c1 + half * 0.5f, Y(612));
        for (int i = 0; i < 2; ++i) {
            const float x = i ? r2 : c1, on = i ? 0.0f : inPlayer;
            card(x, 574, x + half, 654);
            if (on > 0) d.RoundRectStroke(Rect(d, x + 0.75f, Y(574) + 0.75f, x + half - 0.75f, Y(654) - 0.75f), 12 * d.s, Fade(d.accent, open * on), 1.5f * d.s);
            // The little island.
            d.RoundRect(Rect(d, x + 12, Y(582), x + half - 12, Y(626)), 9 * d.s, Fade(D2D1::ColorF(0, 0, 0, 0.55f), open));
            if (i == 0) {  // the player: cover, title, controls; lyrics come in beside them
                d.RoundRect(Rect(d, x + 20, Y(589), x + 40, Y(609)), 4 * d.s, Fade(d.accent, 0.8f * open));
                bar(x + 20, 616, 34, 3, WithA(kWhite, 0.35f));
                bar(x + 66, 592, 62, 4, WithA(kWhite, 0.15f + 0.15f * on));
                bar(x + 66, 602, 70, 4, Mix(WithA(kWhite, 0.15f), kWhite, on));
                bar(x + 66, 612, 50, 4, WithA(kWhite, 0.15f + 0.15f * on));
            } else {  // the first tab: big lyric lines, the first tab dot lit
                bar(x + 22, 592, 74, 4, WithA(kWhite, 0.25f));
                bar(x + 22, 602, 92, 4, WithA(kWhite, 0.55f));
                bar(x + 22, 612, 60, 4, WithA(kWhite, 0.25f));
                for (int k = 0; k < 4; ++k) d.Circle(At(d, x + half - 20, Y(592) + k * 8), (k ? 1.6f : 2.6f) * d.s, Fade(kWhite, (k ? 0.3f : 0.9f) * open));
            }
            Label(d, i ? L"As the first tab" : L"In the player", x + 12, Y(641), 11.5f, Fade(kWhite, open), DWRITE_FONT_WEIGHT_SEMI_BOLD, 110);
            Label(d, on > 0.5f ? L"On" : L"Off", x + half - 12, Y(641), 10.5f, Fade(kGrey, open), DWRITE_FONT_WEIGHT_NORMAL, 40, DWRITE_TEXT_ALIGNMENT_TRAILING);
        }
        // Timing: a tape you drag under a fixed needle, so any amount fits. Minus and plus are the exact steps.
        const float aiMs = 40.0f * Ease(Clamp(float((t - lockAt) / 0.8), 0.0f, 1.0f));
        const float songMs = aiMs + 60.0f * Ease(Clamp(float((t - dragA) / (dragB - dragA)), 0.0f, 1.0f));

        // Sync Assist: what it hears (the singing, top) against where the lyrics are (bottom). Once it is sure, the
        // lyrics slide under the singing. The three dots are the three answers in a row that must agree.
        D2D1_POINT_2F assist{};
        {
            const float on = flip(assistAt);
            const bool byUser = t >= dragA, locked = t >= lockAt;
            card(c1, 662, W - 22, 762);
            if (on > 0) d.RoundRectStroke(Rect(d, 22.75f, Y(662.75f), W - 22.75f, Y(761.25f)), 12 * d.s, Fade(d.accent, open * on), 1.5f * d.s);
            for (int k = 0; k < 5; ++k) {  // a small voice mark
                const float h = (k == 2 ? 7.0f : k % 2 ? 4.5f : 2.5f) * (on > 0.5f && !byUser ? 0.7f + 0.3f * float(std::sin(t * 9 + k * 1.7)) : 1.0f);
                d.RoundRect(Rect(d, 34 + k * 4.0f, Y(679) - h, 36 + k * 4.0f, Y(679) + h), 1 * d.s, Fade(kWhite, open));
            }
            Label(d, L"AI Sync Assist", 62, Y(679), 12, Fade(kWhite, open), DWRITE_FONT_WEIGHT_SEMI_BOLD, 90);
            Label(d, L"experimental \u00b7 voice model", 152, Y(679), 10.5f, Fade(kGrey, open), DWRITE_FONT_WEIGHT_NORMAL, 170);
            d.RoundRect(Rect(d, W - 70, Y(669), W - 34, Y(689)), 10 * d.s, on > 0.5f ? Fade(d.accent, 0.9f * open) : Fade(kFaint, open * 1.8f));
            d.Circle(At(d, Lerp(W - 60, W - 44, on), Y(679)), 7 * d.s, Fade(kWhite, open));
            assist = At(d, W - 52, Y(679));
            // The picture.
            const float x0 = 34, x1 = W - 34;
            const float heard = Clamp(float((t - assistAt - 0.2) / (lockAt - assistAt - 0.5)), 0.0f, 1.0f);
            struct Sung { float a, b; };
            const Sung sung[] = {{0.05f, 0.20f}, {0.26f, 0.45f}, {0.53f, 0.66f}, {0.72f, 0.93f}};
            const float off = byUser ? 0.0f : 11.0f * (1 - Ease(Clamp(float((t - lockAt) / 0.8), 0.0f, 1.0f)));
            for (float x = x0; x < x1; x += 3.5f) {
                const float q = (x - x0) / (x1 - x0);
                float voice = 0.10f;
                for (const Sung& v : sung) {
                    if (q >= v.a && q <= v.b) voice = 0.45f + 0.55f * std::fabs(std::sin(q * 57 + std::cos(q * 91) * 2));
                }
                const bool known = on > 0.5f && q <= heard;
                const float h = known ? 7.5f * voice : 1.0f;
                d.RoundRect(Rect(d, x, Y(706) - h, x + 2, Y(706) + h), 1 * d.s, Fade(known ? d.accent : kGrey, open * (known ? 0.95f : 0.35f)));
            }
            for (const Sung& v : sung) {
                const float a = x0 + v.a * (x1 - x0) + off, b = std::min(x1, x0 + v.b * (x1 - x0) + off);
                d.RoundRect(Rect(d, a, Y(719), b, Y(725)), 3 * d.s, Fade(kWhite, open * (on > 0.5f ? 0.85f : 0.3f)));
            }
            // In words, and the three dots.
            wchar_t st[80];
            if (on < 0.5f) swprintf_s(st, L"Off");
            else if (byUser) swprintf_s(st, L"Waiting \u00b7 you set this song yourself");
            else if (locked) swprintf_s(st, L"In use \u00b7 match 0.82 \u00b7 40 ms earlier");
            else if (heard < 0.6f) swprintf_s(st, L"Listening \u00b7 %d s heard", int(heard * 33));
            else swprintf_s(st, L"Checking \u00b7 match 0.82");
            Label(d, st, 34, Y(745), 11, Fade(locked && !byUser ? kWhite : kGrey, open), DWRITE_FONT_WEIGHT_NORMAL, 230);
            const int agree = on < 0.5f || byUser ? 0 : locked ? 3 : heard > 0.95f ? 2 : heard > 0.6f ? 1 : 0;
            for (int k = 0; k < 3; ++k) d.Circle(At(d, W - 60 + k * 11.0f, Y(745)), 3.2f * d.s, k < agree ? Fade(kGreen, open) : Fade(kWhite, 0.18f * open));
        }
        const auto tape = [&](const wchar_t* name, const wchar_t* who, float ms, float y, float h = 60) {
            card(c1, y, W - 22, y + h);
            wchar_t v[24];
            const int n = int(std::lround(ms));
            if (n) swprintf_s(v, L"%d ms %s", std::abs(n), n > 0 ? L"earlier" : L"later");
            else swprintf_s(v, L"0 ms");
            Label(d, name, 34, Y(y) + 15, 11.5f, Fade(kWhite, open), DWRITE_FONT_WEIGHT_SEMI_BOLD, 130);
            Label(d, v, (62 + W - 90) * 0.5f, Y(y) + 15, 12.5f, Fade(d.accent, open), DWRITE_FONT_WEIGHT_SEMI_BOLD, 120, DWRITE_TEXT_ALIGNMENT_CENTER);
            Label(d, who, W - 34, Y(y) + 15, 10.5f, Fade(kGrey, open), DWRITE_FONT_WEIGHT_NORMAL, 120, DWRITE_TEXT_ALIGNMENT_TRAILING);
            round(L"\xE738", 42, y + 40, 11), round(L"\xE710", W - 70, y + 40, 11), round(L"\xE7A7", W - 42, y + 40, 11);
            const float x0 = 62, x1 = W - 90, mid = (x0 + x1) * 0.5f;
            for (int k = -60; k <= 60; ++k) {  // a tick every 20 ms
                const float x = mid + (k * 20 - ms) * 0.55f;
                if (x < x0 || x > x1) continue;
                const float edge = Clamp(std::min(x - x0, x1 - x) / 30.0f, 0.0f, 1.0f), h = k == 0 ? 9.0f : k % 5 == 0 ? 7.0f : 4.0f;
                d.RoundRect(Rect(d, x - 0.75f, Y(y) + 40 - h, x + 0.75f, Y(y) + 40 + h), 0.75f * d.s, Fade(kWhite, (k % 5 == 0 ? 0.6f : 0.28f) * edge * open));
            }
            d.RoundRect(Rect(d, mid - 1.25f, Y(y) + 28, mid + 1.25f, Y(y) + 52), 1.25f * d.s, Fade(d.accent, open));
            return At(d, mid, Y(y) + 41);
        };
        const D2D1_POINT_2F tapeAt = tape(L"This song", t >= dragA ? L"set by you" : t >= lockAt ? L"by Sync Assist" : L"", songMs, 770);
        tape(L"Speakers", L"all songs", 0, 838, 92);
        {  // the exact steps the old menu had
            const wchar_t* steps[] = {L"\u2212250", L"\u221250", L"\u221210", L"+10", L"+50", L"+250"};
            const float w = (W - 68 - 5 * 5) / 6.0f;
            auto bf = d.Font(11, DWRITE_FONT_WEIGHT_SEMI_BOLD);
            for (int i = 0; i < 6; ++i) {
                const D2D1_RECT_F b = Rect(d, 34 + i * (w + 5), Y(900), 34 + i * (w + 5) + w, Y(921));
                d.RoundRect(b, 10.5f * d.s, Fade(kFaint, open * 1.3f));
                d.Text(steps[i], b, bf.Get(), Fade(kWhite, open), DWRITE_TEXT_ALIGNMENT_CENTER);
            }
        }
        lower = 140;
        // Saved lyrics: how full the cache is, and the bin.
        card(c1, 798, W - 22, 834);
        Glyph(d, L"\xE8D6", At(d, 40, Y(816)), 12, Fade(kWhite, open));
        Label(d, L"Saved lyrics", 56, Y(816), 11.5f, Fade(kWhite, open), DWRITE_FONT_WEIGHT_SEMI_BOLD, 90);
        bar(140, 813.5f, 96, 5, WithA(kWhite, 0.14f));
        bar(140, 813.5f, 96 * 1.2f / 25.0f + 3, 5, d.accent);
        Label(d, L"1.2 of 25 MB", 246, Y(816), 10.5f, Fade(kGrey, open), DWRITE_FONT_WEIGHT_NORMAL, 80);
        round(L"\xE74D", W - 42, 816, 11);

        // File Tray: the files themselves, and what you can do with all of them.
        header(L"File Tray", 856);
        card(c1, 872, W - 22, 924);
        {
            struct File { const wchar_t* g; D2D1_COLOR_F col; };
            const File files[] = {{L"\xEB9F", D2D1::ColorF(0x3B82F6)}, {L"\xEA90", D2D1::ColorF(0xE5484D)}, {L"\xE8A5", D2D1::ColorF(0x8B8D98)}};
            for (int k = 0; k < 3; ++k) {
                const float x = 34 + k * 24.0f;
                d.RoundRect(Rect(d, x - 1.5f, Y(880) - 1.5f, x + 31.5f, Y(916) + 1.5f), 7.5f * d.s, Fade(D2D1::ColorF(0x171414), open));
                d.RoundRect(Rect(d, x, Y(880), x + 30, Y(916)), 6 * d.s, Fade(files[k].col, open));
                Glyph(d, files[k].g, At(d, x + 15, Y(898)), 14, Fade(kWhite, open));
            }
            Label(d, L"3 files", 122, Y(898), 11.5f, Fade(kWhite, open), DWRITE_FONT_WEIGHT_SEMI_BOLD, 50);
            struct Act { const wchar_t* g; const wchar_t* n; float x, w; };
            const Act acts[] = {{L"\xE8EA", L"Send", 168, 58}, {L"\xE77F", L"Paste", 231, 60}, {L"\xE74D", L"Clear", 296, 58}};
            for (const Act& k : acts) {
                d.RoundRect(Rect(d, k.x, Y(884), k.x + k.w, Y(912)), 14 * d.s, Fade(kFaint, open * 1.3f));
                Glyph(d, k.g, At(d, k.x + 14, Y(898)), 11, Fade(kWhite, open));
                Label(d, k.n, k.x + 25, Y(898), 11, Fade(kWhite, open), DWRITE_FONT_WEIGHT_SEMI_BOLD, 40);
            }
        }

        // The phone, and what you can do with it.
        header(L"Phone", 946);
        const bool ringing = t >= ringAt;
        {
            const float shake = ringing ? 1.6f * float(std::sin(t * 42.0)) * (std::fmod(t - ringAt, 1.0) < 0.6 ? 1.0f : 0.0f) : 0.0f;
            const float x = 34 + shake, cx = x + 28;
            if (ringing) {
                for (int k = 0; k < 2; ++k) {
                    const float q = float(std::fmod((t - ringAt) * 0.9 + k * 0.5, 1.0));
                    d.RoundRectStroke(Rect(d, x - 9 * q, Y(964) - 9 * q, x + 56 + 9 * q, Y(1070) + 9 * q), (11 + 9 * q) * d.s, Fade(d.accent, 0.8f * (1 - q) * open), 1.5f * d.s);
                }
            }
            d.RoundRect(Rect(d, x, Y(964), x + 56, Y(1070)), 11 * d.s, Fade(D2D1::ColorF(0x5A5A62), open));
            d.RoundRect(Rect(d, x + 2.5f, Y(966.5f), x + 53.5f, Y(1067.5f)), 9 * d.s, Fade(Mix(D2D1::ColorF(0x15131C), d.accent, ringing ? 0.45f : 0.22f), open));
            d.Circle(At(d, cx, Y(973)), 2 * d.s, Fade(D2D1::ColorF(0, 0, 0), open));
            Glyph(d, ringing ? L"\xEA8F" : L"\xE73E", At(d, cx, Y(1008)), 15, Fade(ringing ? kWhite : kGreen, open));
            Label(d, ringing ? L"Ringing" : L"Paired", cx, Y(1030), 10, Fade(kWhite, open), DWRITE_FONT_WEIGHT_SEMI_BOLD, 54, DWRITE_TEXT_ALIGNMENT_CENTER);
            Label(d, L"Galaxy S24", cx, Y(1054), 8.5f, Fade(kGrey, open), DWRITE_FONT_WEIGHT_NORMAL, 54, DWRITE_TEXT_ALIGNMENT_CENTER);
        }
        const float px = 106, pw = (W - 22 - px - 8) / 2.0f;
        const D2D1_POINT_2F ring = tile(L"\xEA8F", ringing ? L"Stop ringing" : L"Ring phone", L"", px, 962, pw, 51, ringing ? 1.0f : 0.0f);
        tile(L"\xED14", L"Pairing code", L"", px + pw + 8, 962, pw, 51, 0);
        tile(L"\xE8C8", L"Send latest copy", L"Ctrl+Alt+P", px, 1021, pw, 51, 0);
        tile(L"\xE81C", L"Today's copies", L"4 new", px + pw + 8, 1021, pw, 51, 0);
        tile(L"\xE8B7", L"Save folder", L"Downloads", c1, 1080, tw0, 48, 0);
        tile(L"\xE9CE", L"Ask each time", L"Off", c2, 1080, tw0, 48, 0);
        tile(L"\xE8BB", L"Unpair", L"", c3, 1080, tw0, 48, 0);
        if (seen(1152)) {  // the status row, last on the page
            const float y = Y(1152), a = A(y - 4);
            d.RoundRect(Rect(d, 22, y - 13, W - 22, y + 13), 10 * d.s, Fade(kFaint, a));
            d.Circle(At(d, 38, y), 4.5f * d.s, Fade(kGreen, a));
            Label(d, L"Everything's working", 50, y, 12, Fade(kWhite, a), DWRITE_FONT_WEIGHT_SEMI_BOLD, 180);
            Label(d, L"Copy diagnostics", W - 34, y, 11.5f, Fade(kGrey, a), DWRITE_FONT_WEIGHT_NORMAL, 140, DWRITE_TEXT_ALIGNMENT_TRAILING);
        }
        d.rt->PopLayer();

        // The scroll bar: where you are, and that there is more.
        const float trackT = 56, trackB = 250, thumb = (trackB - trackT) * (viewBottom - top) / (contentH - top);
        const float ty = trackT + (trackB - trackT - thumb) * (scroll / maxScroll);
        d.RoundRect(Rect(d, W - 10, ty, W - 7, ty + thumb), 1.5f * d.s, D2D1::ColorF(1, 1, 1, 0.38f * open));

        // The pointer, and the wheel turning.
        const auto mix = [](D2D1_POINT_2F p, D2D1_POINT_2F q, float k) { return D2D1::Point2F(Lerp(p.x, q.x, k), Lerp(p.y, q.y, k)); };
        const D2D1_POINT_2F rest = At(d, W * 0.5f, 170);
        D2D1_POINT_2F m = rest;
        double click = -1;
        const D2D1_POINT_2F tapeGrab = D2D1::Point2F(tapeAt.x + 30 * d.s, tapeAt.y);
        const D2D1_POINT_2F tapeNow = D2D1::Point2F(tapeGrab.x - (songMs - 40.0f) * 0.55f * d.s, tapeAt.y);
        bool held = false;
        if (t < 2.6) m = mix(At(d, W * 0.55f, 26), rest, Ease(float((t - openAt - 0.3) / 0.7)));
        else if (t < 4.2) m = mix(rest, dial, Ease(float((t - 2.6) / 0.45))), click = t - timerAt;
        else if (t < 5.3) m = mix(At(d, 22 + tw0 * 0.5f, 402 - 212), rest, Ease(float((t - 4.2) / 0.3)));
        else if (t < 6.2) m = mix(rest, playerCard, Ease(float((t - 5.3) / 0.45))), click = t - lyricsAt;
        else if (t < 7.6) m = mix(playerCard, assist, Ease(float((t - 6.25) / 0.45))), click = t - assistAt;
        else if (t < 11.3) m = mix(At(d, W - 52, 679 - 490), At(d, W - 90, 250), Ease(float((t - 7.6) / 0.4)));
        else if (t < 13.2) m = t < dragA ? mix(At(d, W - 90, 250), tapeGrab, Ease(float((t - 11.3) / 0.5))) : tapeNow, held = t > dragA - 0.1 && t < dragB;
        else if (t < 16.1) m = mix(At(d, W * 0.5f - 30, 770 + 41 - 658), rest, Ease(float((t - 13.2) / 0.3)));
        else m = mix(rest, ring, Ease(float((t - 16.1) / 0.5))), click = t - ringAt;
        if (open > 0.3f) {
            Ripple(d, m, click);
            d.Cursor(m, held || (click >= 0 && click < 0.12));
        }
        const bool turning = (t > 1.7 && t < 2.4) || (t > 4.5 && t < 5.2) || (t > 10.6 && t < 11.2) || (t > 13.6 && t < 14.3) || (t > 15.3 && t < 15.9);
        if (turning) Label(d, L"scroll", W * 0.5f, H + 20, 11.5f, D2D1::ColorF(1, 1, 1, 0.7f), DWRITE_FONT_WEIGHT_NORMAL, 100, DWRITE_TEXT_ALIGNMENT_CENTER);
    };
    return f;
}

// ── 8. Glow (two stills) ────────────────────────────────────────────────────────────────────────────────────────
// Today's edge glow (the border pulse at the music's level) and a softer one: the same pulse at 35% strength, as a
// new "Edge glow strength" setting would scale it.
Frame GlowFrame(double t, float strength) {
    Frame f;
    f.state = Song(17600 + t * 1000.0, false, 0.85f * strength);
    f.lyricsPill = true;
    return f;
}

// ── 9. Smart audio handoff + call pill ──────────────────────────────────────────────────────────────────────────
Frame SmartAudioFrame(double t) {
    Frame f;
    const double videoOn = 1.0, videoOff = 3.9, backAt = 4.4, callOn = 5.8, callOff = 9.6;
    const bool ducked = t >= videoOn + 0.3 && t < backAt;
    const bool call = t >= callOn && t < callOff;
    const float duck = ducked ? Ease(float((t - videoOn - 0.3) / 0.8)) : (t >= backAt && t < backAt + 0.8 ? 1 - Ease(float((t - backAt) / 0.8)) : 0.0f);
    f.state = Song(26000 + t * 1000.0, false, 0.85f * (1 - 0.8f * duck));
    if (call) {
        f.state.media.playing = false;
        f.state.system.micActive = true;  // Windows says Discord holds the mic: the island's real orange dot
    }
    f.lyricsPill = true;
    float w = kCollapsedLyricsWidth, h = 44;
    int msg = 0;  // 1 stepped aside, 2 back, 3 call
    if (t >= videoOn + 0.3 && t < videoOn + 2.4) msg = 1, w = 360;
    else if (t >= backAt && t < backAt + 1.2) msg = 2, w = 300;
    else if (call) msg = 3, w = 330, h = 54;
    else if (t >= callOff && t < callOff + 1.3) msg = 2, w = 300;
    Track tw{{{0, kCollapsedLyricsWidth}, {videoOn + 0.3, 360}, {videoOn + 2.4, kCollapsedLyricsWidth}, {backAt, 300}, {backAt + 1.2, kCollapsedLyricsWidth},
              {callOn, 330}, {callOff, 300}, {callOff + 1.3, kCollapsedLyricsWidth}}};
    Track th{{{0, 44}, {callOn, 54}, {callOff, 44}}};
    f.width = tw.At(t);
    f.height = th.At(t);
    (void)w;
    (void)h;
    f.erase = [=](Canvas& c, const Draw& d) {
        if (msg) ClearInside(c, d.pill, d.radius, -1e9f, d.pill.right - (msg == 3 ? 26 * d.s : 0));
    };
    f.paint = [=](Draw& d) {
        const float W = PillW(d), H = PillH(d);
        if (msg == 1 && W > 250) {
            AppTile(d, Rect(d, 12, H * 0.5f - 13, 38, H * 0.5f + 13), L"S", kSpotify);
            Glyph(d, L"\xE993", At(d, 44, H * 0.5f + 9), 8, kWhite);
            Label(d, L"Spotify stepped aside", 50, H * 0.5f - 7, 13, kWhite, DWRITE_FONT_WEIGHT_SEMI_BOLD, W - 66);
            Label(d, L"Chrome is playing a video · music at 20%", 50, H * 0.5f + 8, 11, kGrey, DWRITE_FONT_WEIGHT_NORMAL, W - 66);
        } else if (msg == 2 && W > 220) {
            AppTile(d, Rect(d, 12, H * 0.5f - 13, 38, H * 0.5f + 13), L"S", kSpotify);
            Label(d, L"Spotify is back", 50, H * 0.5f - 7, 13, kWhite, DWRITE_FONT_WEIGHT_SEMI_BOLD, W - 66);
            Label(d, t > callOff ? L"the call ended · playing again" : L"the video stopped · full volume", 50, H * 0.5f + 8, 11, kGrey,
                  DWRITE_FONT_WEIGHT_NORMAL, W - 66);
        } else if (msg == 3 && W > 250) {
            AppTile(d, Rect(d, 12, H * 0.5f - 15, 42, H * 0.5f + 15), L"D", kDiscord);
            const int secs = int(t - callOn);
            wchar_t clock[32];
            swprintf_s(clock, L"Call · %02d:%02d", 3 + secs / 60, 12 + secs % 60);
            Label(d, clock, 54, H * 0.5f - 8, 14, kWhite, DWRITE_FONT_WEIGHT_SEMI_BOLD, 160);
            Label(d, L"Discord · music paused · alerts held", 54, H * 0.5f + 9, 11, kGrey, DWRITE_FONT_WEIGHT_NORMAL, 200);
            const bool muted = t >= 7.6;
            const D2D1_POINT_2F mb = At(d, W - 54, H * 0.5f);
            d.Circle(mb, 15 * d.s, muted ? Fade(kRed, 0.85f) : D2D1::ColorF(1, 1, 1, 0.14f));
            Glyph(d, muted ? L"\xEC54" : L"\xE720", mb, 12, kWhite);
            if (t > 6.9 && t < 8.4) {
                const D2D1_POINT_2F p = D2D1::Point2F(Lerp(mb.x + 60 * d.s, mb.x, Ease(float((t - 6.9) / 0.6))), Lerp(mb.y + 50 * d.s, mb.y, Ease(float((t - 6.9) / 0.6))));
                Ripple(d, p, t - 7.6);
                d.Cursor(p, t >= 7.6 && t < 7.72);
            }
            if (t >= 7.6 && t < 9.0) Label(d, L"mutes the PC's microphone (all apps)", W * 0.5f, H + 18, 11, D2D1::ColorF(1, 1, 1, 0.7f),
                                            DWRITE_FONT_WEIGHT_NORMAL, 360, DWRITE_TEXT_ALIGNMENT_CENTER);
        }
        // What starts the video: a small browser window below the island.
        const bool video = t >= videoOn && t < videoOff;
        const float va = video ? Ease(float((t - videoOn) / 0.3)) : (t >= videoOff && t < videoOff + 0.3 ? 1 - Ease(float((t - videoOff) / 0.3)) : 0);
        if (va > 0.01f) {
            const float cx = (d.pill.left + d.pill.right) * 0.5f;
            const D2D1_RECT_F win = D2D1::RectF(cx + 60 * d.s, d.pill.top + 80 * d.s, cx + 290 * d.s, d.pill.top + 222 * d.s);
            d.RoundRect(win, 8 * d.s, D2D1::ColorF(0x202124, va));
            const D2D1_RECT_F vid = D2D1::RectF(win.left + 8 * d.s, win.top + 26 * d.s, win.right - 8 * d.s, win.bottom - 22 * d.s);
            d.RoundRect(vid, 4 * d.s, D2D1::ColorF(0x0b1a2b, va));
            Glyph(d, L"\xE768", D2D1::Point2F((vid.left + vid.right) * 0.5f, (vid.top + vid.bottom) * 0.5f), 18, D2D1::ColorF(1, 1, 1, 0.8f * va));
            Label(d, L"Chrome · lecture video", (win.left - d.pill.left) / d.s + 10, (win.top - d.pill.top) / d.s + 13, 11,
                  D2D1::ColorF(1, 1, 1, 0.75f * va), DWRITE_FONT_WEIGHT_NORMAL, 200);
            const float prog = float(Clamp((t - videoOn) / (videoOff - videoOn), 0.0, 1.0));
            d.RoundRect(D2D1::RectF(vid.left, win.bottom - 13 * d.s, vid.left + (vid.right - vid.left) * prog, win.bottom - 10 * d.s), 1.5f * d.s,
                        D2D1::ColorF(kRed.r, kRed.g, kRed.b, va));
        }
        if (t >= callOn - 0.6 && t < callOn + 0.4) {
            Label(d, L"(a Discord call starts and takes the microphone)", PillW(d) * 0.5f, PillH(d) + 20, 11.5f, D2D1::ColorF(1, 1, 1, 0.7f),
                  DWRITE_FONT_WEIGHT_NORMAL, 420, DWRITE_TEXT_ALIGNMENT_CENTER);
        }
    };
    return f;
}

// ── 10. While you were away ─────────────────────────────────────────────────────────────────────────────────────
Frame AwayFrame(double t) {
    Frame f;
    const double unlockAt = 1.2, resumeAt = 6.2, closeAt = 6.6;
    const bool playing = t >= resumeAt;
    f.state = Song(134000 * 0 + 14400 + std::max(0.0, t - resumeAt) * 1000.0);
    f.state.media.playing = playing;
    f.lyricsPill = true;
    const bool card = t >= unlockAt && t < closeAt;
    Track tw{{{0, kCollapsedLyricsWidth}, {unlockAt, 380}, {closeAt, kCollapsedLyricsWidth}}};
    Track th{{{0, 44}, {unlockAt, 228}, {closeAt, 44}}};
    f.width = tw.At(t);
    f.height = th.At(t);
    f.expanded = f.height > 70;
    f.kind = f.expanded ? IslandKind::Idle : IslandKind::Media;
    f.erase = [=](Canvas& c, const Draw& d) {
        if (f.expanded) ClearInside(c, d.pill, d.radius);
    };
    f.paint = [=](Draw& d) {
        const float W = PillW(d), H = PillH(d);
        if (card && W > 330 && H > 190) {
            const auto rowA = [&](int i) { return Ease(Clamp(float((t - unlockAt - 0.25 - i * 0.07) / 0.3), 0.0f, 1.0f)); };
            Label(d, L"While you were away", 22, 22, 15, Fade(kWhite, rowA(0)), DWRITE_FONT_WEIGHT_SEMI_BOLD);
            Label(d, L"40 min", W - 24, 22, 12, Fade(kGrey, rowA(0)), DWRITE_FONT_WEIGHT_NORMAL, 100, DWRITE_TEXT_ALIGNMENT_TRAILING);
            struct Row { int kind; const wchar_t* tile; D2D1_COLOR_F col; const wchar_t* title; const wchar_t* sub; const wchar_t* action; };
            const Row rows[] = {
                {0, L"W", kWhatsApp, L"WhatsApp · 6 messages", L"Aarav, Riya and 1 more", L"Open"},
                {0, L"M", kMail, L"Mail · 2 new", L"from your university address", L"Open"},
                {1, nullptr, kWhite, L"2 downloads finished", L"blender-4.2…x64.msi, notes.pdf", L"Show"},
                {2, nullptr, kWhite, L"1 file from Galaxy S24", L"IMG_2041.jpg · saved to Island", L"Open"},
                {3, nullptr, kWhite, L"Music paused at 2:14", L"Paper Lanterns · The Night Shift", L"Resume"},
            };
            for (int i = 0; i < 5; ++i) {
                const float a = rowA(i + 1), y = 54 + i * 32 + (1 - a) * 8;
                const Row& r = rows[i];
                const D2D1_RECT_F tile = Rect(d, 22, y - 12, 46, y + 12);
                if (r.kind == 0) AppTile(d, tile, r.tile, Fade(r.col, a));
                else {
                    d.RoundRect(tile, 7 * d.s, Fade(kFaint, a * 1.4f));
                    const D2D1_POINT_2F c = At(d, 34, y);
                    if (r.kind == 1) Glyph(d, L"\xE896", c, 11, Fade(kWhite, a));
                    if (r.kind == 2) Glyph(d, L"\xE8EA", c, 11, Fade(kWhite, a));
                    if (r.kind == 3) DrawCover(d, CoverArt(), tile, 7 * d.s, a);
                }
                Label(d, r.title, 56, y - 6, 12.5f, Fade(kWhite, a), DWRITE_FONT_WEIGHT_SEMI_BOLD, W - 150);
                Label(d, r.sub, 56, y + 8, 11, Fade(kGrey, a), DWRITE_FONT_WEIGHT_NORMAL, W - 150);
                const bool primary = r.kind == 3;
                auto bf = d.Font(11.5f, DWRITE_FONT_WEIGHT_SEMI_BOLD);
                const float bw = d.TextWidth(r.action, bf.Get()) / d.s + 22;
                const D2D1_RECT_F b = Rect(d, W - 24 - bw, y - 11, W - 24, y + 11);
                d.RoundRect(b, 11 * d.s, primary ? Fade(d.accent, 0.85f * a) : Fade(kFaint, a * 1.3f));
                d.Text(r.action, b, bf.Get(), Fade(kWhite, a), DWRITE_TEXT_ALIGNMENT_CENTER);
            }
            Label(d, L"Clear all", W * 0.5f, 220, 11.5f, Fade(kGrey, rowA(6)), DWRITE_FONT_WEIGHT_SEMI_BOLD, 120, DWRITE_TEXT_ALIGNMENT_CENTER);
            // The pointer goes to Resume.
            if (t > 4.6) {
                auto bf = d.Font(11.5f, DWRITE_FONT_WEIGHT_SEMI_BOLD);
                const float bw = d.TextWidth(L"Resume", bf.Get()) / d.s + 22;
                const D2D1_POINT_2F target = At(d, W - 24 - bw * 0.5f, 54 + 4 * 32);
                const float k = Ease(float((t - 4.6) / 0.8));
                const D2D1_POINT_2F p = D2D1::Point2F(Lerp(target.x - 120 * d.s, target.x, k), Lerp(target.y + 90 * d.s, target.y, k));
                Ripple(d, p, t - resumeAt);
                d.Cursor(p, t >= resumeAt && t < resumeAt + 0.12);
            }
        }
        const float lockA = 1 - Clamp(float((t - unlockAt + 0.3) / 0.3), 0.0f, 1.0f);
        LockScreen(d, lockA, L"40 minutes later: you sign back in");
    };
    return f;
}

// ── 11. Continue on phone ───────────────────────────────────────────────────────────────────────────────────────
void PhoneMock(const Draw& d, float alpha, bool playing, double posSec, float lit) {
    if (alpha <= 0.01f) return;
    const float cx = (d.pill.left + d.pill.right) * 0.5f;
    const D2D1_RECT_F body = D2D1::RectF(cx + 250 * d.s, d.pill.top + 60 * d.s, cx + 362 * d.s, d.pill.top + 290 * d.s);
    d.RoundRect(body, 18 * d.s, D2D1::ColorF(0.12f, 0.12f, 0.14f, alpha));
    const D2D1_RECT_F scr = D2D1::RectF(body.left + 5 * d.s, body.top + 5 * d.s, body.right - 5 * d.s, body.bottom - 5 * d.s);
    d.RoundRect(scr, 14 * d.s, D2D1::ColorF(0.02f + 0.06f * lit, 0.02f + 0.05f * lit, 0.05f + 0.08f * lit, alpha));
    Label(d, L"Galaxy S24", (scr.left - d.pill.left) / d.s + 51, (scr.top - d.pill.top) / d.s + 14, 9.5f, D2D1::ColorF(1, 1, 1, 0.55f * alpha),
          DWRITE_FONT_WEIGHT_NORMAL, 100, DWRITE_TEXT_ALIGNMENT_CENTER);
    if (lit > 0.01f) {
        const float a = alpha * lit;
        const D2D1_RECT_F art = D2D1::RectF(scr.left + 14 * d.s, scr.top + 34 * d.s, scr.right - 14 * d.s, scr.top + 34 * d.s + (scr.right - scr.left - 28 * d.s));
        DrawCover(d, CoverArt(), art, 8 * d.s, a);
        const float ty = (art.bottom - d.pill.top) / d.s;
        const float lx = (scr.left - d.pill.left) / d.s;
        Label(d, L"Paper Lanterns", lx + 9, ty + 14, 10.5f, D2D1::ColorF(1, 1, 1, a), DWRITE_FONT_WEIGHT_SEMI_BOLD, 90);
        Label(d, L"The Night Shift", lx + 9, ty + 27, 9, D2D1::ColorF(1, 1, 1, 0.6f * a), DWRITE_FONT_WEIGHT_NORMAL, 90);
        const float bx0 = scr.left + 9 * d.s, bx1 = scr.right - 9 * d.s, by = art.bottom + 42 * d.s;
        const float prog = float(posSec / 203.0);
        d.RoundRect(D2D1::RectF(bx0, by, bx1, by + 3 * d.s), 1.5f * d.s, D2D1::ColorF(1, 1, 1, 0.2f * a));
        d.RoundRect(D2D1::RectF(bx0, by, bx0 + (bx1 - bx0) * prog, by + 3 * d.s), 1.5f * d.s, D2D1::ColorF(1, 1, 1, 0.9f * a));
        wchar_t pos[16];
        swprintf_s(pos, L"%d:%02d", int(posSec) / 60, int(posSec) % 60);
        Label(d, pos, lx + 9, (by - d.pill.top) / d.s + 11, 8.5f, D2D1::ColorF(1, 1, 1, 0.6f * a), DWRITE_FONT_WEIGHT_NORMAL, 40);
        Glyph(d, playing ? L"\xE769" : L"\xE768", D2D1::Point2F((scr.left + scr.right) * 0.5f, by + 26 * d.s), 13, D2D1::ColorF(1, 1, 1, a));
    }
}

Frame PhoneFrame(double t) {
    Frame f;
    // Part 1: the phone button on the open player moves the song to the phone; "Bring back" returns it.
    // Part 2: with "When I lock the PC, move music to my phone" on, locking moves it; unlocking offers it back.
    const double clickAt = 1.3, movedAt = 1.5, arrivedAt = 2.3, backClick = 3.7, backAt = 4.0, lockAt = 5.9, unlockAt = 7.9;
    const bool onPhone = (t >= arrivedAt && t < backAt) || t >= lockAt + 0.3;
    // The song's second: playing on whichever device has it.
    const double pos = 134.0 + t;
    f.state = Song(14400 + t * 1000.0);
    f.state.media.playing = !onPhone;
    const Settings s = GetSettingsCopy();
    const bool player = t < movedAt;
    const bool phonePill = (t >= movedAt && t < backAt) || t >= unlockAt;
    if (player) {
        f.expanded = true;
    } else {
        f.lyricsPill = true;
        // Size: the spring from the player to the phone pill, to the lyrics pill and back.
        Track tw{{{0, MediaLayout::kExpandedWidth}, {movedAt, 330}, {backAt, kCollapsedLyricsWidth}, {unlockAt, 330}}};
        Track th{{{0, MediaExpandedHeight(s)}, {movedAt, 44}}};
        f.width = tw.At(t);
        f.height = th.At(t);
        f.expanded = f.height > 70;
    }
    f.erase = [=](Canvas& c, const Draw& d) {
        if (phonePill && !f.expanded) ClearInside(c, d.pill, d.radius);
    };
    f.paint = [=](Draw& d) {
        const float W = PillW(d), H = PillH(d);
        if (player) {
            // A phone button left of the controls (the lyrics button sits on the right).
            const D2D1_POINT_2F b = At(d, 44, H - 38);
            const bool pressed = t >= clickAt;
            d.Circle(b, 16 * d.s, pressed ? Fade(d.accent, 0.9f) : D2D1::ColorF(1, 1, 1, 0.12f));
            Glyph(d, L"\xE8EA", b, 13, kWhite);
            const float k = Ease(float((t - 0.4) / 0.8));
            const D2D1_POINT_2F p = D2D1::Point2F(Lerp(b.x + 120 * d.s, b.x, k), Lerp(b.y + 70 * d.s, b.y, k));
            Ripple(d, p, t - clickAt);
            d.Cursor(p, t >= clickAt && t < clickAt + 0.12);
        } else if (phonePill && W > 250) {
            Glyph(d, L"\xE8EA", At(d, 22, H * 0.5f), 13, kWhite);
            const bool later = t >= unlockAt;
            const bool moving = !later && t < arrivedAt;
            Label(d, later ? L"Music is on your phone" : moving ? L"Moving to Galaxy S24\u2026" : L"Playing on Galaxy S24", 42, H * 0.5f - 7, 13, kWhite, DWRITE_FONT_WEIGHT_SEMI_BOLD, W - 130);
            wchar_t sub[64];
            swprintf_s(sub, later ? L"moved when you locked \u00b7 %d:%02d" : L"Paper Lanterns \u00b7 %d:%02d", int(pos) / 60, int(pos) % 60);
            Label(d, sub, 42, H * 0.5f + 8, 11, kGrey, DWRITE_FONT_WEIGHT_NORMAL, W - 130);
            const D2D1_RECT_F bb = Rect(d, W - 88, H * 0.5f - 12, W - 14, H * 0.5f + 12);
            const bool pressed = !later && t >= backClick;
            d.RoundRect(bb, 12 * d.s, pressed ? Fade(d.accent, 0.9f) : D2D1::ColorF(1, 1, 1, 0.14f));
            auto bf = d.Font(11.5f, DWRITE_FONT_WEIGHT_SEMI_BOLD);
            d.Text(L"Bring back", bb, bf.Get(), kWhite, DWRITE_TEXT_ALIGNMENT_CENTER);
            if (!later && t > 2.9) {
                const D2D1_POINT_2F target = D2D1::Point2F((bb.left + bb.right) * 0.5f, (bb.top + bb.bottom) * 0.5f);
                const float k = Ease(float((t - 2.9) / 0.6));
                const D2D1_POINT_2F p = D2D1::Point2F(Lerp(target.x + 40 * d.s, target.x, k), Lerp(target.y + 80 * d.s, target.y, k));
                Ripple(d, p, t - backClick);
                d.Cursor(p, t >= backClick && t < backClick + 0.12);
            }
        }
        // The phone: dark until the song arrives; paused again when it comes back to the PC.
        const float phoneA = Ease(Clamp(float((t - 0.2) / 0.4), 0.0f, 1.0f));
        const bool lit = t >= arrivedAt;
        PhoneMock(d, phoneA, onPhone, pos, lit ? Ease(Clamp(float((t - arrivedAt) / 0.4), 0.0f, 1.0f)) : 0.0f);
        if (t >= backAt + 0.6 && t < lockAt + 0.2) {
            Label(d, L"Setting: \u201cWhen I lock the PC, move music to my phone\u201d", PillW(d) * 0.5f, PillH(d) + 22, 11.5f,
                  D2D1::ColorF(1, 1, 1, 0.8f), DWRITE_FONT_WEIGHT_NORMAL, 460, DWRITE_TEXT_ALIGNMENT_CENTER);
        }
        const float lockA = Clamp(float((t - lockAt) / 0.2), 0.0f, 1.0f) * (1 - Clamp(float((t - unlockAt) / 0.25), 0.0f, 1.0f));
        LockScreen(d, lockA, L"the song carries on on the phone, from the same second");
        if (lockA > 0.01f) PhoneMock(d, 1.0f, true, pos, 1.0f);
    };
    return f;
}


// ══ The built features, recorded from the mod's own drawing code (real-qol-*) ══════════════════════════════════
// Same timing and sizes as the approved mockups above; the island is drawn only by the mod. What is painted on top is
// the scene around it (lock screen, the phone), never the island.
double g_realBase = 0.0;  // the recorder's clock at t = 0
double T0(double sec) { return g_realBase + sec; }
Frame Real(Frame m) {
    Frame f;
    f.state = m.state;
    f.width = m.width;
    f.height = m.height;
    f.lyricsPill = m.lyricsPill;
    f.before = [prev = m.before](double t, double at) {
        g_realBase = std::round((at - t) * 1000.0) / 1000.0;
        if (prev) prev(t, at);
    };
    return f;
}
PixelsRef NoIcon() { return PixelsRef(); }

Frame RealNotify(double t) {
    Frame f = Real(NotifyFrame(t));
    const double t1 = 0.8, t2 = 2.7, t3 = 5.9, hoverAt = 6.6, openAt = 7.4, endAt = 8.4, copyAt = 4.3;
    if (t < t1 || t >= endAt) return f;
    const int idx = t < t2 ? 0 : t < t3 ? 1 : 2;
    const Toast& k = kToasts[idx];
    NotificationSnapshot& n = f.state.notification;
    n.active = true;
    n.app = k.app;
    n.title = k.title;
    n.body = k.body;
    n.aumid = idx == 1 ? L"" : L"5319275A.WhatsAppDesktop_cv1g1gvanyjgm!App";
    n.code = idx == 1 ? L"482913" : L"";
    n.queued = 2 - idx;
    n.shownAt = T0(idx == 0 ? t1 : idx == 1 ? t2 : t3);
    n.arrivedAt = n.shownAt;
    n.expiresAt = T0(endAt + 1);
    if (idx == 1 && t >= copyAt) n.copiedAt = T0(copyAt);
    if (idx == 2 && t >= openAt) n.openingAt = T0(openAt);
    f.kind = IslandKind::Notification;
    f.hover = t >= hoverAt;
    return f;
}

Frame RealPeek(double t) {
    Frame f = Real(PeekFrame(t));
    const double change = 1.0, swipe = 4.3, swipeEnd = 4.75;
    f.state.media.titleChangedAt = T0(t < swipeEnd ? change : swipeEnd);
    const double peekUntil = t >= change && t < change + 2.6 ? T0(change + 2.5) : t >= swipeEnd ? T0(swipeEnd + 2.5) : -1.0;
    const double swipeAt = t >= swipe ? T0(swipe) : -100.0;
    f.before = [peekUntil, swipeAt, change, swipe, swipeEnd](double tt, double at) {
        g_realBase = std::round((at - tt) * 1000.0) / 1000.0;
        g_songPeekUntil = tt >= change && tt < change + 2.6 ? g_realBase + change + 2.5 : tt >= swipeEnd ? g_realBase + swipeEnd + 2.5 : -1.0;
        g_swipeSkipAt = tt >= swipe ? g_realBase + swipe : -100.0;
        (void)peekUntil, (void)swipeAt;
    };
    return f;
}

Frame RealMixer(double t) {
    Frame f = Real(MixerFrame(t));
    const double dragA = 1.4, dragB = 2.5, muteAt = 3.3, outAt = 4.7;
    f.kind = IslandKind::Idle;
    f.expanded = true;
    f.idleTab = SoundTabIndex(GetSettingsCopy());
    SoundSnapshot& s = f.state.sound;
    s.master = 0.64f;
    const bool buds = t >= outAt;
    s.outputs = {{L"spk", L"Speakers", 0, !buds}, {L"buds", L"Galaxy Buds2 Pro", 1, buds}, {L"hp", L"Headphones", 1, false}};
    if (buds) s.outputChangedAt = T0(outAt), s.outputChangedTo = L"Galaxy Buds2 Pro";
    const float chrome = t < dragA ? 0.55f : Lerp(0.55f, 0.25f, Ease(float((t - dragA) / (dragB - dragA))));
    const auto lvl = [&](int i, float v) { return v * float(0.55 + 0.45 * std::fabs(std::sin(t * (5.0 + i * 1.3) + i))); };
    SoundAppRow sp{L"spotify.exe", L"Spotify", NoIcon(), 0.80f, false, lvl(0, 0.8f), true, T0(t)};
    SoundAppRow ch{L"chrome.exe", L"Chrome", NoIcon(), chrome, false, lvl(1, chrome), false, T0(t)};
    const bool muted = t >= muteAt;
    SoundAppRow dc{L"discord.exe", L"Discord", NoIcon(), 1.0f, muted, muted ? 0.0f : lvl(2, 1.0f), false, T0(t) - 0.5};
    s.apps = {sp, ch, dc};
    return f;
}

Frame RealRoute(double t, bool three) {
    Frame f = Real(RouteFrame(t, three));
    const double steamOut = 1.7, mainSpk = 4.0, mainBuds = 6.0, steamBack = 8.2, ask = 1.7, pick = 3.2;
    f.kind = IslandKind::Idle;
    f.expanded = true;
    f.idleTab = SoundTabIndex(GetSettingsCopy());
    SoundSnapshot& s = f.state.sound;
    const bool spk = !three && t >= mainSpk && t < mainBuds;
    const bool pinned = three ? t >= pick : t >= steamOut && t < steamBack;
    const std::wstring mainId = spk ? L"spk" : L"buds", to = three ? L"mon" : L"spk";
    s.master = spk ? 0.60f : 0.38f;
    s.canRoute = true;
    s.outputs = {{L"spk", L"Speaker", 0, spk}, {L"buds", L"Buds3 Pro", 1, !spk}};
    if (three) s.outputs.push_back({L"mon", L"Monitor", 2, false});
    const auto lvl = [&](int i, float v) { return v * float(0.55 + 0.45 * std::fabs(std::sin(t * (5.0 + i * 1.3) + i))); };
    s.apps = {{L"spotify.exe", L"Spotify", NoIcon(), 0.80f, false, lvl(0, 0.8f), true, T0(t), mainId, false},
              {L"chrome.exe", L"Chrome", NoIcon(), 0.55f, false, lvl(1, 0.55f), false, T0(t), mainId, false},
              {L"steam.exe", L"Steam", NoIcon(), 1.0f, false, lvl(2, 1.0f), false, T0(t) - 0.5, pinned ? to : mainId, pinned}};
    if (!three && t >= mainSpk) s.outputChangedAt = T0(t < mainBuds ? mainSpk : mainBuds), s.outputChangedTo = spk ? L"Speaker" : L"Buds3 Pro";
    if (t >= (three ? pick : steamOut)) {
        s.routeApp = L"Steam";
        s.routeTo = three ? L"Monitor" : t < steamBack ? L"Speaker" : L"";
        s.routeChangedAt = T0(three ? pick : t < steamBack ? steamOut : steamBack);
    }
    f.before = [three, ask, pick](double tt, double at) {
        g_realBase = std::round((at - tt) * 1000.0) / 1000.0;
        if (three && tt >= ask && tt < pick) g_soundRouteAsk = {L"steam.exe", g_realBase + ask};
        else g_soundRouteAsk = {};
    };
    return f;
}

Frame RealSwipe(double t) {
    Frame f = Real(SwipeFrame(t));
    const double s1 = 1.3, s2 = 3.3, page = 5.0, s3 = 6.1;
    const Settings st = GetSettingsCopy();
    f.expanded = true;
    f.kind = t < page ? IslandKind::Media : IslandKind::Idle;
    f.idleTab = t < page ? MediaTabIndex(st) : 1;
    f.before = [=](double tt, double at) {
        g_realBase = std::round((at - tt) * 1000.0) / 1000.0;
        g_swipeSkipAt = tt >= s3 ? g_realBase + s3 : tt >= s2 ? g_realBase + s2 : tt >= s1 ? g_realBase + s1 : -100.0;
        g_swipeDir = tt >= s2 && tt < s3 ? -1 : 1;
    };
    return f;
}

Frame RealEdge(double t) {
    Frame m = EdgeFrame(t), f = Real(m);
    const auto keyed = [](double t, const std::vector<std::pair<double, float>>& k) {
        float v = k[0].second;
        for (size_t i = 1; i < k.size(); ++i) v = Lerp(v, k[i].second, Ease(float((t - k[i - 1].first) / (k[i].first - k[i - 1].first))));
        return v;
    };
    const float bright = keyed(t, {{1.2, 80}, {2.2, 30}, {2.5, 30}, {3.2, 65}}), volume = keyed(t, {{4.4, 38}, {5.4, 72}});
    f.kind = m.kind;
    f.expanded = m.expanded;
    f.idleTab = m.idleTab;
    f.before = [=](double tt, double at) {
        g_realBase = std::round((at - tt) * 1000.0) / 1000.0;
        const bool second = tt >= 4.3;
        g_edgeSide = tt < 1.1 ? 0 : second ? 2 : 1;
        g_edgeLevel = (second ? volume : bright) / 100.0f;
        g_edgeOnOpen = true;
        g_edgeBeganAt = g_realBase + (second ? 4.3 : 1.1);
        g_edgeSliding = (tt >= 1.1 && tt < 3.48) || (tt >= 4.3 && tt < 5.78);
        g_edgeEndedAt = g_realBase + (second ? 5.78 : 3.48);
    };
    return f;
}

Frame RealHelpers(double t) {
    Frame f = Real(HelpersFrame(t));
    const double lockAt = 0.9, unlockAt = 2.4, awakeAt = 4.4, netAt = 7.0, backAt = 8.5, endAt = 9.8;
    const bool music = t < awakeAt - 0.4;
    if (!music) f.kind = IslandKind::Idle;
    StatusPillSnapshot& p = f.state.status;
    const auto pill = [&](int icon, const wchar_t* l1, const wchar_t* l2, double at) {
        p.active = true, p.icon = icon, p.line1 = l1, p.line2 = l2, p.shownAt = T0(at), p.expiresAt = T0(at + 9);
        f.kind = IslandKind::Status;
    };
    if (t >= unlockAt && t < unlockAt + 1.4) pill(1, L"Welcome back · music resumed", L"paused while the PC was locked", unlockAt);
    else if (t >= awakeAt && t < awakeAt + 1.5) pill(2, L"Keep awake · 1 hour", L"the PC won't sleep until 11:42", awakeAt);
    else if (t >= netAt && t < backAt) pill(3, L"Internet lost", L"Wi-Fi is connected, but nothing gets through", netAt);
    else if (t >= backAt && t < endAt) pill(4, L"Back online", L"offline for 42 s", backAt);
    const bool awake = t >= awakeAt;
    f.before = [awake, awakeAt](double tt, double at) {
        g_realBase = std::round((at - tt) * 1000.0) / 1000.0;
        g_keepAwakeUntil = awake ? g_realBase + awakeAt + 3600.0 : 0.0;
    };
    f.paint = [t, lockAt, unlockAt](Draw& d) {
        const float lockA = Clamp(float((t - lockAt) / 0.2), 0.0f, 1.0f) * (1 - Clamp(float((t - unlockAt) / 0.25), 0.0f, 1.0f));
        LockScreen(d, lockA, L"meanwhile the island has paused Spotify; it plays again when you unlock");
    };
    return f;
}

Frame RealQuick(double t) {
    Frame m = QuickFrame(t);
    Frame f = Real(m);
    const double openAt = 0.7, awakeAt = 1.7, statusAt = 5.6, closeAt = 8.0;
    const bool open = f.height > 70;
    if (open) f.kind = IslandKind::Quick;
    f.before = [prev = m.before, open, awake = t >= awakeAt, problem = t >= statusAt, openAt, awakeAt](double tt, double at) {
        g_realBase = std::round((at - tt) * 1000.0) / 1000.0;
        if (prev) prev(tt, at);
        g_quickOpen = open;
        g_quickOpenedAt = g_realBase + openAt;
        g_keepAwakeUntil = awake ? g_realBase + awakeAt + 3600.0 : 0.0;
        g_notifAccess = problem ? 2 : 1;
    };
    (void)closeAt;
    return f;
}

// The scrolling page, with the mod's own state set at the mockup's times (its own drawing, nothing painted on top).
Frame RealQuickAll(double t) {
    Frame f = Real(QuickAllFrame(t));
    const double openAt = 0.6, timerAt = 3.2, lyricsAt = 5.9, assistAt = 6.9, lockAt = 9.4, dragA = 12.0, dragB = 12.9, ringAt = 16.8;
    const bool open = f.height > 70;
    if (open) f.kind = IslandKind::Quick;
    SharedState& st = f.state;
    st.mediaSources = {{L"spotify", L"Spotify", L"", true, NoIcon()}, {L"chrome", L"Chrome", L"", false, NoIcon()}};
    const wchar_t* names[] = {L"photo.png", L"notes.pdf", L"data.csv"};
    for (const wchar_t* n : names) {
        FileTrayItem item;
        item.name = n;
        item.path = std::wstring(L"C:\\x\\") + n;
        st.fileTrayItems.push_back(item);
    }
    st.phone.name = L"Galaxy S24";
    st.phone.ringing = t >= ringAt;
    const auto run = [t](double a, double b, float by) { return by * Ease(Clamp(float((t - a) / (b - a)), 0.0f, 1.0f)); };
    const float scroll = run(1.7, 2.4, 212) + run(4.5, 5.2, 278) + run(10.6, 11.2, 168) + run(13.6, 14.3, 218) + run(15.3, 15.9, 1018.0f - 876.0f);
    if (t >= timerAt) {
        st.timer.active = st.timer.running = true;
        st.timer.totalSeconds = 1500;
        st.timer.endsAt = g_realBase + timerAt + 1500.0;
    }
    f.before = [=, prev = f.before](double tt, double at) {
        if (prev) prev(tt, at);
        g_realBase = std::round((at - tt) * 1000.0) / 1000.0;
        g_quickOpen = open;
        g_quickOpenedAt = g_realBase + openAt;
        g_quickScroll = g_quickScrollTarget = scroll;
        g_notifAccess = 1;
        g_dropReady = true;
        const int inPlayer = tt >= lyricsAt, assist = tt >= assistAt;
        static int was = -1;
        if (was != inPlayer * 2 + assist) {
            was = inPlayer * 2 + assist;
            g_hostValues[L"CollapsedLyrics"] = 1;
            g_hostValues[L"ExpandOnHoverOverride"] = 1;
            g_hostValues[L"MediaTabLyricsOverride"] = inPlayer;
            g_hostValues[L"MediaTabLyricsOverrideBase"] = Wh_GetIntSetting(L"Modules.MediaTabLyrics") != 0;
            g_hostValues[L"LyricsAutoSyncOverride"] = assist;
            g_hostValues[L"LyricsAutoSyncOverrideBase"] = Wh_GetIntSetting(L"Modules.LyricsAutoSync") != 0;
            LoadSettings();
            std::lock_guard lock(g_settingsMutex);
            g_settings.lyrics = g_settings.clipboardTab = g_settings.fileTrayModule = true;
        }
        {
            std::lock_guard lock(g_stateMutex);
            if (g_clipRows.empty()) {
                for (int i = 0; i < 4; ++i) {
                    ClipRow r;
                    r.item.id = 100 + i;
                    r.item.at = ClipHistory::StartOfToday() + 1 + i;
                    g_clipRows.push_back(r);
                }
            }
        }
        g_lyricsCacheBytes = uint64_t(1.2 * 1048576);
        g_lyricsCacheCountsValid = true;
        const bool byUser = tt >= dragA, locked = tt >= lockAt;
        const float heard = Clamp(float((tt - assistAt - 0.2) / (lockAt - assistAt - 0.5)), 0.0f, 1.0f);
        const float ai = 40.0f * Ease(Clamp(float((tt - lockAt) / 0.8), 0.0f, 1.0f));
        g_lyricsSongKey = 1;
        g_lyricsSongOffsetMs = int(std::lround(ai + 60.0f * Ease(Clamp(float((tt - dragA) / (dragB - dragA)), 0.0f, 1.0f))));
        g_lyricsSongOffsetUser = byUser;
        g_syncAssistLocked = locked;
        g_syncAssistWhyNot = !assist ? 1 : byUser ? 5 : 0;
        g_syncAssistListener = 1;
        g_syncAssistHeardSec = int(heard * 33);
        g_syncAssistLastFit = heard < 0.6f ? -1 : 82;
        g_syncAssistAgree = heard > 0.95f ? 2 : heard > 0.6f ? 1 : 0;
        // What it would have heard: the mockup's four phrases. The lines are 40 ms late, at the picture's true scale.
        SyncPicture pic;
        pic.leftMs = 0;
        const double sung[][2] = {{0.05, 0.20}, {0.26, 0.45}, {0.53, 0.66}, {0.72, 0.93}};
        for (int c = 0; c < SyncPicture::kColumns && assist; ++c) {
            const double q = (c + 0.5) / SyncPicture::kColumns;
            if (q > heard) break;
            float v = 0.1f;
            for (const auto& p : sung) {
                if (q >= p[0] && q <= p[1]) v = 0.45f + 0.55f * float(std::fabs(std::sin(q * 57 + std::cos(q * 91) * 2)));
            }
            pic.voice[c] = v;
        }
        for (const auto& p : sung) pic.lines.push_back({p[0] * 10000 + 40, p[1] * 10000 + 40});
        std::lock_guard lock(g_syncPictureMutex);
        g_syncPicture = pic;
    };
    return f;
}

// Quick settings in unusual states, a still each second: a problem, no phone, an empty File Tray, many music apps,
// a paused break, and the light theme. Scrolled to a different part each time.
Frame RealQuickEdge(double t) {
    Frame f;
    f.state = Song(22000);
    f.width = 380;
    f.height = 300;
    f.kind = IslandKind::Quick;
    const int step = int(t);
    for (const wchar_t* n : {L"Spotify", L"Chrome", L"VLC media player", L"Foobar2000"}) f.state.mediaSources.push_back({n, n, L"", false, NoIcon()});
    f.state.timer.active = f.state.timer.isBreak = true;
    f.state.timer.totalSeconds = 300;
    f.state.timer.remainingAtPause = 128;
    f.before = [step](double tt, double at) {
        g_realBase = std::round((at - tt) * 1000.0) / 1000.0;
        g_quickOpen = true;
        g_quickOpenedAt = at - 5;
        g_notifAccess = 2;
        g_dropReady = false;
        g_lyricsSongKey = 0;
        g_syncAssistWhyNot = 3;
        static int was = -1;
        if (was != step) {
            was = step;
            g_hostValues[kThemeValueName] = step >= 5 ? 7 : 0;
            g_hostValues[L"LyricsAutoSyncOverride"] = 1;
            g_hostValues[L"LyricsAutoSyncOverrideBase"] = Wh_GetIntSetting(L"Modules.LyricsAutoSync") != 0;
            LoadSettings();
            std::lock_guard lock(g_settingsMutex);
            g_settings.lyrics = g_settings.fileTrayModule = true;
        }
        const float at_[] = {0, 330, 600, 760, 5000, 0, 600, 5000};
        g_quickScroll = g_quickScrollTarget = std::min(at_[std::min(step, 7)], g_quickMaxScroll > 0 ? g_quickMaxScroll : 5000.0f);
    };
    return f;
}

// Real presses on the Sound tab through the window's own handler: the per-app output buttons next to what was there.
int SoundClickTest(Renderer& r) {
    int bad = 0;
    const auto check = [&](const wchar_t* what, bool ok) {
        wprintf(L"  %ls %ls\n", ok ? L"ok  " : L"FAIL", what);
        if (!ok) ++bad;
    };
    const auto setup = [&](int outputs) {
        std::lock_guard lock(g_stateMutex);
        g_state = IdleState();
        SoundSnapshot& s = g_state.sound;
        s.master = 0.5f;
        s.canRoute = true;
        s.outputs = {{L"spk", L"Speaker", 0, false}, {L"buds", L"Buds3 Pro", 1, true}, {L"mon", L"Monitor", 2, false}};
        s.outputs.resize(size_t(outputs));
        if (outputs == 1) s.outputs[0].isDefault = true;
        const std::wstring mainId = outputs == 1 ? L"spk" : L"buds";
        s.apps = {{L"spotify.exe", L"Spotify", NoIcon(), 0.8f, false, 0.0f, true, 3.0, mainId, false},
                  {L"steam.exe", L"Steam", NoIcon(), 1.0f, false, 0.0f, false, 2.0, mainId, false}};
        g_soundRoute.clear();
        g_soundSetOutput.clear();
        g_soundToggleMute.clear();
        g_soundRouteAsk = {};
    };
    const auto draw = [&] {
        const Settings s = GetSettingsCopy();
        g_idleTab = SoundTabIndex(s);
        const Activity a{IslandKind::Idle, 380.0f * s.sizeScale, 184.0f * s.sizeScale};
        for (int i = 0; i < 40; ++i) {
            static double now = NowSeconds();
            now = std::max(now + 1.0 / 60.0, NowSeconds());
            SharedState st;
            {
                std::lock_guard lock(g_stateMutex);
                st = g_state;
            }
            r.Render(st, s, a, std::nullopt, a.width, a.height, 0.0f, true, false, now);
        }
    };
    const auto find = [&](SoundHitKind kind, const wchar_t* key) -> const SoundHit* {
        for (const SoundHit& h : g_soundHits) if (h.kind == kind && h.key == key) return &h;
        return nullptr;
    };
    const auto press = [&](SoundHitKind kind, const wchar_t* key) {
        const SoundHit* h = find(kind, key);
        if (!h) return false;
        const float x = (h->r.left + h->r.right) * 0.5f, y = (h->r.top + h->r.bottom) * 0.5f;
        const MediaContentPoint o = MediaContentFromClient(0, 0), u = MediaContentFromClient(100, 100);
        if (!o.valid || !u.valid) return false;
        const int cx = int(std::lround((x - o.x) / (u.x - o.x) * 100)), cy = int(std::lround((y - o.y) / (u.y - o.y) * 100));
        OverlayWndProc(nullptr, WM_LBUTTONDOWN, 0, MAKELPARAM(cx, cy));
        draw();
        return true;
    };
    const auto steam = [&] { std::lock_guard lock(g_stateMutex); return g_state.sound.apps[1]; };
    const auto mainOutput = [&] { std::lock_guard lock(g_stateMutex); for (auto& o : g_state.sound.outputs) if (o.isDefault) return o.id; return std::wstring(); };

    setup(1), draw();
    check(L"one output: no button, today's layout", !find(SoundHitKind::Route, L"steam.exe") && find(SoundHitKind::Mute, L"steam.exe"));
    setup(2), draw();
    check(L"two outputs: a press sends the app to the other one",
          press(SoundHitKind::Route, L"steam.exe") && steam().pinned && steam().output == L"spk" && g_soundRoute[L"steam.exe"] == L"spk");
    check(L"the main output stays", mainOutput() == L"buds" && g_soundSetOutput.empty());
    check(L"the main switch still works", press(SoundHitKind::Output, L"spk") && mainOutput() == L"spk" && g_soundSetOutput == L"spk");
    check(L"... and the app stays where it was sent", steam().pinned && steam().output == L"spk");
    press(SoundHitKind::Output, L"buds");
    check(L"pressed again: back to the main output",
          press(SoundHitKind::Route, L"steam.exe") && !steam().pinned && steam().output == L"buds" && g_soundRoute[L"steam.exe"].empty());
    check(L"mute works beside it", press(SoundHitKind::Mute, L"steam.exe") && steam().muted && g_soundToggleMute.size() == 1);
    setup(3), draw();
    check(L"three outputs: a press asks", press(SoundHitKind::Route, L"steam.exe") && g_soundRouteAsk.key == L"steam.exe" && !steam().pinned);
    check(L"a chip answers", press(SoundHitKind::Output, L"mon") && steam().pinned && steam().output == L"mon" && g_soundRouteAsk.key.empty());
    check(L"... without touching the main output", mainOutput() == L"buds" && g_soundSetOutput.empty());
    check(L"the main output's chip: follow it again", press(SoundHitKind::Route, L"steam.exe") && press(SoundHitKind::Output, L"buds") &&
                                                          !steam().pinned && g_soundRoute[L"steam.exe"].empty());
    g_soundRoute.clear();
    check(L"anything else: never mind", press(SoundHitKind::Route, L"steam.exe") && press(SoundHitKind::Mute, L"spotify.exe") &&
                                            g_soundRouteAsk.key.empty() && g_soundRoute.empty() && g_soundToggleMute.empty());
    {
        std::lock_guard lock(g_stateMutex);
        g_state = IdleState();
    }
    return bad;
}

// The Windows side on this PC, changing nothing: the audio sessions thread for a moment, the levels set to what they
// already are, and what the touchpad says about itself. Prints counts only, no names.
int LiveProbe() {
    g_stopEvent = CreateEventW(nullptr, TRUE, FALSE, nullptr);
    g_soundWake = CreateEventW(nullptr, FALSE, FALSE, nullptr);
    EdgeSlides::g_wake = CreateEventW(nullptr, FALSE, FALSE, nullptr);
    {
        std::lock_guard lock(g_settingsMutex);
        g_settings.soundTab = true;
        g_settings.smartAudio = 0;
    }
    g_soundTabSeenAt = NowSeconds() + 1.5;
    HANDLE sound = CreateThread(nullptr, 0, SoundThreadProc, nullptr, 0, nullptr);
    Sleep(1800);
    SoundSnapshot snd;
    {
        std::lock_guard lock(g_stateMutex);
        snd = g_state.sound;
        g_state.system.volumePercent = int(std::lround(snd.master * 100));
        g_state.system.volumeMuted = snd.masterMuted;
    }
    int own = 0, placed = 0;
    for (const SoundAppRow& a : snd.apps) own += a.pinned, placed += !a.output.empty();
    wprintf(L"  outputs %d, apps %d (placed %d, on their own output %d), per-app outputs %ls, volume read %ls\n", int(snd.outputs.size()), int(snd.apps.size()),
            placed, own, snd.canRoute ? L"yes" : L"no", snd.master >= 0 ? L"yes" : L"no");
    HANDLE levels = CreateThread(nullptr, 0, EdgeSlides::LevelThreadProc, nullptr, 0, nullptr);
    SYSTEM_POWER_STATUS power = {};
    GetSystemPowerStatus(&power);
    const int before = ReadPanelBrightness(power.ACLineStatus != 0);
    if (before >= 0) EdgeSlides::g_wantBrightness = before;
    SetEvent(EdgeSlides::g_wake);
    Sleep(1500);
    const int after = ReadPanelBrightness(power.ACLineStatus != 0);
    wprintf(L"  brightness readable %ls, set to itself: %ls, taken %ls\n", before >= 0 ? L"yes" : L"no", before == after ? L"same" : L"CHANGED",
            EdgeSlides::g_wantBrightness.load() < 0 ? L"yes" : L"no");
    {
        CoInitializeEx(nullptr, COINIT_MULTITHREADED);
        EdgeSlides::Brightness b;
        wprintf(L"  brightness screens %d, set returns %d\n", b.Open() ? int(b.screens.size()) : 0, before >= 0 ? int(b.Set(before)) : -1);
        ComPtr<IAudioEndpointVolume> e;
        ComPtr<IMMDeviceEnumerator> en;
        ComPtr<IMMDevice> dev;
        float v = -1, w = -2;
        if (SUCCEEDED(CoCreateInstance(__uuidof(MMDeviceEnumerator), nullptr, CLSCTX_ALL, IID_PPV_ARGS(&en))) &&
            SUCCEEDED(en->GetDefaultAudioEndpoint(eRender, eConsole, &dev)) &&
            SUCCEEDED(dev->Activate(__uuidof(IAudioEndpointVolume), CLSCTX_ALL, nullptr, reinterpret_cast<void**>(e.GetAddressOf()))) && SUCCEEDED(e->GetMasterVolumeLevelScalar(&v))) {
            BOOL m = FALSE;
            e->GetMute(&m);
            ComPtr<IAudioEndpointVolume> fresh;
            const bool ok = m ? true : EdgeSlides::SetVolume(fresh, v);
            e->GetMasterVolumeLevelScalar(&w);
            wprintf(L"  volume set to itself: %ls\n", ok && std::fabs(v - w) < 0.005f ? L"same" : L"FAILED");
        }
    }
    UINT n = 0;
    GetRawInputDeviceList(nullptr, &n, sizeof(RAWINPUTDEVICELIST));
    std::vector<RAWINPUTDEVICELIST> list(n);
    n = GetRawInputDeviceList(list.data(), &n, sizeof(RAWINPUTDEVICELIST));
    for (UINT i = 0; i < n && n != UINT(-1); ++i) {
        RID_DEVICE_INFO info = {sizeof(info)};
        UINT size = sizeof(info);
        if (list[i].dwType != RIM_TYPEHID || GetRawInputDeviceInfoW(list[i].hDevice, RIDI_DEVICEINFO, &info, &size) == UINT(-1)) continue;
        if (info.hid.usUsagePage != 0x0D || info.hid.usUsage != 0x05) continue;
        const EdgeSlides::Pad& pad = EdgeSlides::PadFor(list[i].hDevice);
        wprintf(L"  touchpad: %d finger slot(s) per report, %.0f x %.0f, aspect %.2f, palm flag %ls\n", int(pad.fingers.size()), pad.maxX, pad.maxY, pad.aspect,
                pad.hasConfidence ? L"yes" : L"no");
    }
    EdgeSlides::Listen(true);
    wprintf(L"  listening to it: %ls\n", EdgeSlides::g_listening ? L"yes" : L"no");
    EdgeSlides::Shutdown();
    SetEvent(g_stopEvent);
    const bool ended = WaitForSingleObject(sound, 4000) == WAIT_OBJECT_0 && WaitForSingleObject(levels, 4000) == WAIT_OBJECT_0;
    wprintf(L"  threads ended: %ls\n", ended ? L"yes" : L"NO");
    return ended ? 0 : 1;
}

// Real clicks on the page through the window's own handlers. Nothing that reaches the PC's microphone, files or phone.
int QuickClickTest(Renderer& r) {
    int bad = 0;
    const auto check = [&](const wchar_t* what, bool ok) {
        wprintf(L"  %ls %ls\n", ok ? L"ok  " : L"FAIL", what);
        if (!ok) ++bad;
    };
    SharedState st = Song(22000);
    st.mediaSources = {{L"spotify", L"Spotify", L"", true, NoIcon()}};
    const auto draw = [&] {
        const Settings s = GetSettingsCopy();
        const Activity a{IslandKind::Quick, 380.0f * s.sizeScale, 300.0f * s.sizeScale};
        for (int i = 0; i < 40; ++i) {  // long enough for the wheel to settle
            static double now = NowSeconds();
            now += 1.0 / 60.0;
            g_quickOpenedAt = now - 5;
            {
                std::lock_guard lock(g_stateMutex);
                st.timer = g_state.timer;
            }
            r.Render(st, s, a, std::nullopt, a.width, a.height, 0.0f, false, false, now);
        }
    };
    const auto client = [&](float x, float y, int* cx, int* cy) {  // the inverse of QuickLocalPoint
        const D2D1_RECT_F& q = g_quickRect;
        const float mx = (q.left + q.right) * 0.5f, my = (q.top + q.bottom) * 0.5f;
        *cx = int(std::lround((x + q.left - mx) * g_quickScale + mx));
        *cy = int(std::lround((y + q.top - my) * g_quickScale + my));
    };
    const auto find = [&](QuickHitKind kind, int value) -> const QuickHit* {
        for (const QuickHit& h : g_quickHits) if (h.kind == kind && h.value == value) return &h;
        return nullptr;
    };
    const auto show = [&](QuickHitKind kind, int value) {  // scroll with the wheel until it is fully in view
        g_quickScrollTarget = g_quickScroll = 0;
        draw();
        for (int i = 0; i < 40; ++i) {
            const QuickHit* h = find(kind, value);
            if (h && h->r.bottom < 270) return true;
            QuickWheel(-60);
            draw();
        }
        return find(kind, value) != nullptr;
    };
    const auto click = [&](QuickHitKind kind, int value) {
        if (!show(kind, value)) return false;
        const D2D1_RECT_F h = find(kind, value)->r;
        int cx, cy;
        client((h.left + h.right) * 0.5f, (h.top + h.bottom) * 0.5f, &cx, &cy);
        QuickClick(nullptr, cx, cy);
        draw();
        return true;
    };
    QuickOpen(true);
    g_dropReady = true;
    g_notifAccess = 1;
    g_lyricsSongKey = 42;
    g_lyricsSongOffsetMs = 0;
    g_lyricsSongOffsetUser = false;
    LoadSettings();
    draw();
    check(L"the page scrolls", g_quickMaxScroll > 900);
    const bool assist = GetSettingsCopy().lyricsSyncAssist;
    check(L"AI Sync Assist switches", click(QuickHitKind::Assist, 0) && GetSettingsCopy().lyricsSyncAssist != assist);
    check(L"and back", click(QuickHitKind::Assist, 0) && GetSettingsCopy().lyricsSyncAssist == assist);
    const bool player = GetSettingsCopy().mediaTabLyrics;
    check(L"lyrics in the player", click(QuickHitKind::Command, 15) && GetSettingsCopy().mediaTabLyrics != player);
    click(QuickHitKind::Command, 15);
    check(L"song +100", click(QuickHitKind::Command, kLyricsSongMenuIdBase) && g_lyricsSongOffsetMs == 100 && g_lyricsSongOffsetUser);
    check(L"song -100", click(QuickHitKind::Command, kLyricsSongMenuIdBase + 1) && g_lyricsSongOffsetMs == 0);
    check(L"song reset", click(QuickHitKind::Command, kLyricsSongMenuIdBase + 2) && !g_lyricsSongOffsetUser);
    if (show(QuickHitKind::SongTape, 0)) {
        const D2D1_RECT_F h = find(QuickHitKind::SongTape, 0)->r;
        int x0, y0, x1, y1;
        client(200, (h.top + h.bottom) * 0.5f, &x0, &y0);
        client(200 - 55, (h.top + h.bottom) * 0.5f, &x1, &y1);
        QuickClick(nullptr, x0, y0);
        QuickDragTo(x0, y0, true);
        check(L"a press on the tape changes nothing", g_lyricsSongOffsetMs == 0 && !g_lyricsSongOffsetUser);
        QuickClick(nullptr, x0, y0);
        for (int i = 1; i <= 10; ++i) QuickDragTo(x0 + (x1 - x0) * i / 10, y0, false);
        draw();
        QuickDragTo(x1, y1, true);
        check(L"dragging it 55 px left: about 100 ms earlier", std::abs(g_lyricsSongOffsetMs - 100) <= 3 && g_lyricsSongOffsetUser && !g_quickTape.which);
    } else check(L"song tape on the page", false);
    ResetSongSync();
    const int device = LyricsDeviceOffsetMs();
    check(L"all songs +250", click(QuickHitKind::Command, kLyricsSyncMenuIdBase + 3) && LyricsDeviceOffsetMs() == device + 250);
    check(L"all songs -50", click(QuickHitKind::Command, kLyricsSyncMenuIdBase + 5) && LyricsDeviceOffsetMs() == device + 200);
    check(L"all songs reset", click(QuickHitKind::Command, kLyricsSyncMenuIdBase + 7) && LyricsDeviceOffsetMs() == device);
    check(L"music source", click(QuickHitKind::Source, 1) && GetPreferredMediaSource() == L"spotify");
    check(L"back to automatic", click(QuickHitKind::Source, 0) && GetPreferredMediaSource().empty());
    const auto timer = [] { std::lock_guard lock(g_stateMutex); return g_state.timer; };
    check(L"50 min timer", click(QuickHitKind::Command, 31) && timer().active && timer().running && timer().totalSeconds == 3000);
    check(L"pause", click(QuickHitKind::Command, 33) && timer().active && !timer().running);
    check(L"stop", click(QuickHitKind::Command, 34) && !timer().active);
    const bool overlay = g_gameOverlayPinned;
    check(L"game overlay", click(QuickHitKind::Command, 3) && g_gameOverlayPinned != overlay);
    click(QuickHitKind::Command, 3);
    check(L"Porcelain", click(QuickHitKind::Theme, 7) && GetSettingsCopy().themePreset == ThemePreset::Porcelain);
    check(L"custom colours", click(QuickHitKind::Theme, kCustomThemeIndex) && GetSettingsCopy().themePreset == ThemePreset::Custom);
    click(QuickHitKind::Theme, 0);
    check(L"unpair asks first", click(QuickHitKind::Unpair, 0) && !IslandDrop::g_unpairRequested);
    if (const QuickHit* h = find(QuickHitKind::Unpair, 0)) {
        int cx, cy;
        client((h->r.left + h->r.right) * 0.5f, (h->r.top + h->r.bottom) * 0.5f, &cx, &cy);
        g_quickUnpairAt = NowSeconds();
        QuickClick(nullptr, cx, cy);
        check(L"and then does it", IslandDrop::g_unpairRequested);
        IslandDrop::g_unpairRequested = false;
    }
    QuickWheel(-100000);
    draw();
    check(L"the wheel stops at the end", std::fabs(g_quickScroll - g_quickMaxScroll) < 0.5f && find(QuickHitKind::Status, 0));
    int cx, cy;
    client(371, g_quickBar.bottom - 5, &cx, &cy);
    QuickClick(nullptr, cx, cy);
    client(371, 20, &cx, &cy);
    QuickDragTo(cx, cy, true);
    draw();
    check(L"the scroll bar drags to the top", g_quickScroll < 0.5f && g_quickBarGrab < 0);
    bool inside = true;
    for (const QuickHit& h : g_quickHits) inside = inside && h.r.bottom <= 296.5f;
    check(L"nothing is clickable outside the view", inside);
    check(L"hide closes the page", click(QuickHitKind::CommandClose, 40) && !g_quickOpen && g_manuallyHidden);
    g_manuallyHidden = false;
    QuickOpen(false);
    return bad;
}

Frame RealSmartAudio(double t) {
    Frame f = Real(SmartAudioFrame(t));
    const double videoOn = 1.0, backAt = 4.4, callOn = 5.8, callOff = 9.6;
    SoundNoteSnapshot& n = f.state.soundNote;
    const auto note = [&](int kind, double at, double secs) {
        n.active = true, n.kind = kind, n.music = L"Spotify", n.other = L"Chrome", n.shownAt = T0(at), n.expiresAt = T0(at + secs);
        f.kind = IslandKind::SoundNote;
    };
    if (t >= videoOn + 0.3 && t < videoOn + 2.4) note(1, videoOn + 0.3, 2.1);
    else if (t >= backAt && t < backAt + 1.2) note(2, backAt, 1.2);
    else if (t >= callOn && t < callOff) {
        f.state.call = {true, L"Discord", NoIcon(), T0(callOn) - 192.0, true};
        f.state.micMute.muted = t >= 7.6;
        f.kind = IslandKind::Call;
    } else if (t >= callOff && t < callOff + 1.3) note(3, callOff, 1.3);
    return f;
}

Frame RealAway(double t) {
    Frame f = Real(AwayFrame(t));
    const double unlockAt = 1.2, closeAt = 6.6;
    if (t >= unlockAt && t < closeAt && f.height > 70) {
        f.kind = IslandKind::Away;
        AwayCardSnapshot& c = f.state.away;
        c.active = true;
        c.shownAt = T0(unlockAt);
        c.awaySeconds = 40 * 60;
        // The rows as BuildAwayCard makes them, from what came in while the PC was locked.
        const std::vector<AwayCore::Notice> notices = {
            {L"WhatsApp", L"wa!App", L"Aarav"}, {L"WhatsApp", L"wa!App", L"Riya"}, {L"Mail", L"mail!App", L"University office"},
            {L"WhatsApp", L"wa!App", L"Aarav"}, {L"WhatsApp", L"wa!App", L"Kabir"}, {L"WhatsApp", L"wa!App", L"Riya"},
            {L"Mail", L"mail!App", L"University office"}, {L"WhatsApp", L"wa!App", L"Aarav"}};
        for (const AwayCore::Group& g : AwayCore::GroupByApp(notices)) {
            AwayRow r;
            r.kind = 0, r.app = g.app, r.title = AwayCore::GroupTitle(g), r.sub = AwayCore::GroupFrom(g), r.aumid = g.aumid, r.action = L"Open";
            c.rows.push_back(r);
        }
        AwayRow dl;
        dl.kind = 1, dl.title = L"2 downloads finished", dl.sub = L"blender-4.2.3-windows-x64.msi, notes.pdf", dl.action = L"Show";
        AwayRow fl;
        fl.kind = 2, fl.title = L"1 file from Galaxy S24", fl.sub = L"IMG_2041.jpg · saved to Island", fl.action = L"Open";
        AwayRow mu;
        mu.kind = 3, mu.title = L"Music paused at 2:14", mu.sub = L"Paper Lanterns · The Night Shift", mu.icon = f.state.media.art, mu.action = L"Resume";
        c.rows.push_back(dl), c.rows.push_back(fl), c.rows.push_back(mu);
    }
    f.paint = [t, unlockAt](Draw& d) {
        LockScreen(d, 1 - Clamp(float((t - unlockAt + 0.3) / 0.3), 0.0f, 1.0f), L"40 minutes later: you sign back in");
    };
    return f;
}

Frame RealPhone(double t) {
    Frame m = PhoneFrame(t);
    Frame f = Real(m);
    const double movedAt = 1.5, arrivedAt = 2.3, backClick = 3.7, backAt = 4.0, lockAt = 5.9, unlockAt = 7.9;
    f.state.media.sourceAppUserModelId = L"SpotifyAB.SpotifyMusic_zpdnekdrzrea0!Spotify";
    f.expanded = m.expanded;
    const bool phonePill = (t >= movedAt && t < backAt) || t >= unlockAt;
    if (phonePill && !f.expanded) {
        f.kind = IslandKind::Phone;
        PhoneMusicSnapshot& p = f.state.phoneMusic;
        p.device = L"Galaxy S24";
        p.title = L"Paper Lanterns";
        p.positionMs = (134.0 + (t >= unlockAt ? unlockAt : arrivedAt)) * 1000.0;
        p.positionAt = T0(t >= unlockAt ? unlockAt : arrivedAt);
        p.shownAt = T0(t >= unlockAt ? unlockAt : movedAt);
        p.expiresAt = T0(100);
        if (t >= unlockAt) p.stage = 3;
        else if (t < arrivedAt) p.stage = 1, p.line1 = L"Moving to Galaxy S24…";
        else p.stage = t >= backClick ? 5 : 2, p.line1 = t >= backClick ? L"Bringing it back…" : L"";
    }
    f.before = [](double tt, double at) {
        g_realBase = std::round((at - tt) * 1000.0) / 1000.0;
        if (g_hostSettings[L"Modules.SpotifyClientId"] != L"0123456789abcdef0123456789abcdef") {
            g_hostSettings[L"Modules.SpotifyClientId"] = L"0123456789abcdef0123456789abcdef";
            LoadSettings();
        }
    };
    // The scene: the phone beside the PC, and the lock screen.
    f.paint = [t, arrivedAt, backAt, lockAt, unlockAt](Draw& d) {
        const bool onPhone = (t >= arrivedAt && t < backAt) || t >= lockAt + 0.3;
        const double pos = 134.0 + t;
        PhoneMock(d, Ease(Clamp(float((t - 0.2) / 0.4), 0.0f, 1.0f)), onPhone, pos,
                  t >= arrivedAt ? Ease(Clamp(float((t - arrivedAt) / 0.4), 0.0f, 1.0f)) : 0.0f);
        const float lockA = Clamp(float((t - lockAt) / 0.2), 0.0f, 1.0f) * (1 - Clamp(float((t - unlockAt) / 0.25), 0.0f, 1.0f));
        LockScreen(d, lockA, L"the song carries on on the phone, from the same second");
        if (lockA > 0.01f) PhoneMock(d, 1.0f, true, pos, 1.0f);
    };
    return f;
}
}  // namespace

int wmain(int argc, wchar_t** argv) {
    if (argc < 3) {
        fwprintf(stderr, L"usage: qol_mockups <mod.wh.cpp> <out dir> [scene ...]\n");
        return 2;
    }
    SetProcessDpiAwarenessContext(DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2);
    g_hostDir = argv[2];
    CreateDirectoryW(g_hostDir.c_str(), nullptr);
    LoadDefaults(argv[1]);
    g_hostSettings[L"Appearance.SizeScale"] = L"1.5";
    g_hostSettings[L"Appearance.AutoDpiScale"] = L"false";
    g_hostSettings[L"Modules.Lyrics"] = L"true";
    g_hostSettings[L"Modules.KaraokeLyrics"] = L"true";
    for (const wchar_t* on : {L"Modules.Weather", L"Modules.AirQuality", L"Modules.Transfers", L"Modules.ClipboardTab", L"Modules.BluetoothTab"}) {
        g_hostSettings[on] = L"true";
    }
    g_hostValues[L"CollapsedLyrics"] = 1;
    g_fixtureDir = (std::filesystem::path(argv[0]).parent_path().parent_path() / L"fixtures").wstring();
    CoInitializeEx(nullptr, COINIT_APARTMENTTHREADED);
    LoadSettings();

    {
        const auto read = [](const wchar_t* name) {
            std::ifstream in{std::filesystem::path(g_fixtureDir) / name, std::ios::binary};
            return std::string(std::istreambuf_iterator<char>(in), std::istreambuf_iterator<char>());
        };
        int offset = INT_MIN;
        WeatherData::ParseAirQuality(read(L"openmeteo-aq-bangalore.json"), &g_air, &offset);
        WeatherData::ParseWttr(read(L"wttr-bangalore.json"), false, offset, &g_weather);
        g_weather.city = L"Pune";
        g_weather.lastUpdated = 1e12;
        g_air.fetchedAt = 1e12;
    }
    {
        const Settings s = GetSettingsCopy();
        g_tabNames.assign(size_t(ActiveTabCount(s)), L"");
        const auto put = [](int i, const wchar_t* n) { if (i >= 0 && i < int(g_tabNames.size())) g_tabNames[size_t(i)] = n; };
        put(0, L"Clock");
        put(1, L"Calendar");
        put(WeatherTabIndexIn(s, false), L"Weather");
        put(WeatherTabIndexIn(s, false) + 1, L"Air quality");
        put(TransfersTabIndexIn(s, false), L"Transfers");
        put(HardwareMonitorTabIndex(s), L"Hardware");
        put(FileTrayTabIndex(s), L"File Tray");
        put(ClipboardTabIndex(s), L"Clipboard");
        put(BluetoothTabIndex(s), L"Bluetooth");
        for (auto& n : g_tabNames) if (n.empty()) n = L"Tab";
    }

    Renderer r;
    Canvas c;
    if (!r.Initialize(nullptr) || !c.Init()) {
        fwprintf(stderr, L"the renderer didn't start\n");
        return 1;
    }
    std::set<std::wstring> wanted(argv + 3, argv + argc);
    const auto want = [&](const wchar_t* name) { return wanted.empty() || wanted.count(name) > 0; };
    Recorder rec0{r, c, g_hostDir};
    // QOL_RAW=1: only the island, nothing painted on top (to check what the real island draws underneath).
    struct Rec {
        Recorder& r;
        bool raw = _wgetenv(L"QOL_RAW") != nullptr;
        int& failed = r.failed;
        void Record(const std::wstring& name, double secs, const Scene& scene) {
            if (!raw) return r.Record(name, secs, scene);
            r.Record(name + L"-raw", secs, [scene](double t) { Frame f = scene(t); f.erase = nullptr; f.paint = nullptr; return f; });
        }
    } rec{rec0};
    if (want(L"qol-hover")) {
        rec.Record(L"qol-hover-today", 6.6, [](double t) { return HoverFrame(t, false); });
        rec.Record(L"qol-hover-new", 6.6, [](double t) { return HoverFrame(t, true); });
    }
    if (want(L"qol-tabs")) rec.Record(L"qol-tabs", 6.2, TabsFrame);
    if (want(L"qol-notify")) rec.Record(L"qol-notify", 9.0, NotifyFrame);
    if (want(L"qol-peek")) rec.Record(L"qol-peek", 7.6, PeekFrame);
    if (want(L"qol-mixer")) rec.Record(L"qol-mixer", 7.0, MixerFrame);
    if (want(L"qol-route")) rec.Record(L"qol-route", 10.4, [](double t) { return RouteFrame(t, false); });
    if (want(L"qol-route-three")) rec.Record(L"qol-route-three", 5.4, [](double t) { return RouteFrame(t, true); });
    if (want(L"qol-swipe")) rec.Record(L"qol-swipe", 8.6, SwipeFrame);
    if (want(L"qol-edge")) rec.Record(L"qol-edge", 11.4, EdgeFrame);
    if (want(L"qol-helpers")) rec.Record(L"qol-helpers", 10.2, HelpersFrame);
    if (want(L"qol-quick")) {
        rec.Record(L"qol-quick", 8.8, QuickFrame);
        g_hostValues.erase(L"PillOpacityOverride");
        g_hostValues.erase(kThemeValueName);
        LoadSettings();
    }
    if (wanted.count(L"qol-quick-all")) rec.Record(L"qol-quick-all", 19.4, QuickAllFrame);
    if (wanted.count(L"qol-glow")) {  // only when asked: the halo is already a setting (Border pulses with the music)
        rec.Record(L"qol-glow-today", 1.0, [](double t) { return GlowFrame(t, 1.0f); });
        rec.Record(L"qol-glow-new", 1.0, [](double t) { return GlowFrame(t, 0.35f); });
    }
    if (want(L"qol-smart-audio")) rec.Record(L"qol-smart-audio", 11.2, SmartAudioFrame);
    if (want(L"qol-away")) rec.Record(L"qol-away", 7.6, AwayFrame);
    if (want(L"qol-phone")) rec.Record(L"qol-phone", 9.6, PhoneFrame);
    // The built ones (only when asked by name).
    if (wanted.count(L"real-qol-notify")) rec0.Record(L"real-qol-notify", 9.0, RealNotify);
    if (wanted.count(L"real-qol-peek")) rec0.Record(L"real-qol-peek", 7.6, RealPeek);
    if (wanted.count(L"real-qol-mixer")) rec0.Record(L"real-qol-mixer", 7.0, RealMixer);
    if (wanted.count(L"real-qol-route")) rec0.Record(L"real-qol-route", 10.4, [](double t) { return RealRoute(t, false); });
    if (wanted.count(L"real-qol-route-three")) rec0.Record(L"real-qol-route-three", 5.4, [](double t) { return RealRoute(t, true); });
    if (wanted.count(L"real-qol-swipe")) rec0.Record(L"real-qol-swipe", 8.6, RealSwipe);
    if (wanted.count(L"real-qol-edge")) {
        rec0.Record(L"real-qol-edge", 11.4, RealEdge);
        g_edgeSide = 0;
    }
    if (wanted.count(L"live-probe")) rec0.failed += LiveProbe();
    if (wanted.count(L"sound-clicks")) {
        const int bad = SoundClickTest(rec0.r);
        wprintf(bad ? L"recorded sound-clicks: %d FAILED\n" : L"recorded sound-clicks: all passed\n", bad);
        rec0.failed += bad;
    }
    if (wanted.count(L"real-qol-helpers")) rec0.Record(L"real-qol-helpers", 10.2, RealHelpers);
    if (wanted.count(L"real-qol-quick")) {
        rec0.Record(L"real-qol-quick", 8.8, RealQuick);
        g_hostValues.erase(L"PillOpacityOverride");
        g_hostValues.erase(kThemeValueName);
        LoadSettings();
    }
    if (wanted.count(L"real-quick-edge")) {
        rec0.Record(L"real-quick-edge", 8.0, RealQuickEdge, 4.0);
        g_hostValues.erase(kThemeValueName);
        LoadSettings();
    }
    if (wanted.count(L"quick-clicks")) {
        const int bad = QuickClickTest(rec0.r);
        wprintf(bad ? L"recorded quick-clicks: %d FAILED\n" : L"recorded quick-clicks: all passed\n", bad);
        rec0.failed += bad;
    }
    if (wanted.count(L"real-qol-quick-all")) {
        rec0.Record(L"real-qol-quick-all", 19.4, RealQuickAll);
        for (const wchar_t* k : {L"CollapsedLyrics", L"ExpandOnHoverOverride", L"MediaTabLyricsOverride", L"LyricsAutoSyncOverride"}) g_hostValues.erase(k);
        LoadSettings();
    }
    if (wanted.count(L"real-qol-smart-audio")) rec0.Record(L"real-qol-smart-audio", 11.2, RealSmartAudio);
    if (wanted.count(L"real-qol-away")) rec0.Record(L"real-qol-away", 7.6, RealAway);
    if (wanted.count(L"real-qol-phone")) rec0.Record(L"real-qol-phone", 9.6, RealPhone);
    return rec.failed ? 1 : 0;
}
