// The mockup kit, shared by mockups.cpp and qol_mockups.cpp. Animated mockups of features, and recordings of them as built ("real-" names). The mod's real renderer draws the island frame by frame on
// a virtual clock, then each idea is painted on top of that frame, so the mockup looks like the real island. The
// frames are saved as PNGs; mockup_gif.py turns them into GIFs. Nothing is shown on screen.
//   build\mockups.exe <mod .wh.cpp> <out dir> [mockup ...]      (no names: all of them)
#include "host/host_api.h"

#include "../dynamic-island-for-windows.wh.cpp"

#include <dwrite_3.h>

#include <filesystem>
#include <fstream>
#include <functional>
#include <map>
#include <sstream>

namespace {

std::map<std::wstring, std::wstring> g_hostSettings;
std::map<std::wstring, int> g_hostValues;
std::wstring g_hostDir;

std::wstring Widen(const std::string& s) {
    if (s.empty()) return {};
    const int n = MultiByteToWideChar(CP_UTF8, 0, s.data(), int(s.size()), nullptr, 0);
    std::wstring w(size_t(n), L'\0');
    MultiByteToWideChar(CP_UTF8, 0, s.data(), int(s.size()), w.data(), n);
    return w;
}

std::string Trim(std::string s) {
    const size_t a = s.find_first_not_of(" \t\r\n");
    if (a == std::string::npos) return {};
    s = s.substr(a, s.find_last_not_of(" \t\r\n") - a + 1);
    if (s.size() >= 2 && ((s.front() == '"' && s.back() == '"') || (s.front() == '\'' && s.back() == '\''))) {
        s = s.substr(1, s.size() - 2);
    }
    return s;
}

void LoadDefaults(const std::wstring& modPath) {
    std::ifstream in{std::filesystem::path(modPath)};
    std::string line, group;
    bool inside = false;
    while (std::getline(in, line)) {
        if (!line.empty() && line.back() == '\r') line.pop_back();
        if (line.find("==WindhawkModSettings==") != std::string::npos) {
            if (inside) break;
            inside = true;
            continue;
        }
        if (!inside) continue;
        if (line.rfind("- ", 0) == 0 && line.back() == ':') {
            group = line.substr(2, line.size() - 3);
            continue;
        }
        if (line.rfind("  - ", 0) == 0) {
            const size_t colon = line.find(':', 4);
            if (colon == std::string::npos) continue;
            g_hostSettings[Widen(group + "." + line.substr(4, colon - 4))] = Widen(Trim(line.substr(colon + 1)));
        }
    }
}

}  // namespace

int Wh_GetIntSetting(PCWSTR valueName, ...) {
    const auto it = g_hostSettings.find(valueName);
    if (it == g_hostSettings.end()) return 0;
    if (it->second == L"true") return 1;
    if (it->second == L"false") return 0;
    return _wtoi(it->second.c_str());
}
PCWSTR Wh_GetStringSetting(PCWSTR valueName, ...) {
    const auto it = g_hostSettings.find(valueName);
    return _wcsdup(it == g_hostSettings.end() ? L"" : it->second.c_str());
}
void Wh_FreeStringSetting(PCWSTR string) { free(const_cast<wchar_t*>(string)); }
int Wh_GetIntValue(PCWSTR valueName, int defaultValue) {
    const auto it = g_hostValues.find(valueName);
    return it == g_hostValues.end() ? defaultValue : it->second;
}
BOOL Wh_SetIntValue(PCWSTR valueName, int value) {
    g_hostValues[valueName] = value;
    return TRUE;
}
std::map<std::wstring, std::wstring> g_hostStrings;  // the mod's stored text values
size_t Wh_GetStringValue(PCWSTR valueName, PWSTR stringBuffer, size_t bufferChars) {
    if (!stringBuffer || !bufferChars) return 0;
    const auto it = g_hostStrings.find(valueName);
    const std::wstring v = it == g_hostStrings.end() ? std::wstring() : it->second;
    wcsncpy_s(stringBuffer, bufferChars, v.c_str(), _TRUNCATE);
    return wcslen(stringBuffer);
}
BOOL Wh_SetStringValue(PCWSTR valueName, PCWSTR value) {
    g_hostStrings[valueName] = value ? value : L"";
    return TRUE;
}
size_t Wh_GetModStoragePath(PWSTR pathBuffer, size_t bufferChars) {
    const std::wstring p = g_hostDir + L"\\storage";
    CreateDirectoryW(p.c_str(), nullptr);
    if (p.size() + 1 > bufferChars) return 0;
    wcscpy_s(pathBuffer, bufferChars, p.c_str());
    return p.size();
}
BOOL Wh_SetFunctionHook(void*, void*, void**) { return TRUE; }
void HostLog(PCWSTR, ...) {}

namespace {

// ---------------------------------------------------------------------------------------------------------------
// Small maths helpers.
constexpr float kPi = 3.14159265f;
float Ease(float t) { t = Clamp(t, 0.0f, 1.0f); return t * t * (3.0f - 2.0f * t); }
float EaseOut(float t) { t = Clamp(t, 0.0f, 1.0f); return 1.0f - (1.0f - t) * (1.0f - t) * (1.0f - t); }
float Lerp(float a, float b, float t) { return a + (b - a) * t; }
float Span(float t, float a, float b) { return Clamp((t - a) / (b - a), 0.0f, 1.0f); }
D2D1_COLOR_F WithA(D2D1_COLOR_F c, float a) { c.a = a; return c; }
D2D1_COLOR_F Mix(D2D1_COLOR_F a, D2D1_COLOR_F b, float t) {
    return D2D1::ColorF(Lerp(a.r, b.r, t), Lerp(a.g, b.g, t), Lerp(a.b, b.b, t), Lerp(a.a, b.a, t));
}
// Hue rotation and saturation boost in HSV.
D2D1_COLOR_F Hsv(float h, float s, float v, float a = 1.0f) {
    h = std::fmod(std::fmod(h, 360.0f) + 360.0f, 360.0f) / 60.0f;
    const int i = int(h);
    const float f = h - i, p = v * (1 - s), q = v * (1 - s * f), u = v * (1 - s * (1 - f));
    float r = v, g = u, b = p;
    switch (i) {
        case 1: r = q, g = v, b = p; break;
        case 2: r = p, g = v, b = u; break;
        case 3: r = p, g = q, b = v; break;
        case 4: r = u, g = p, b = v; break;
        case 5: r = v, g = p, b = q; break;
        default: break;
    }
    return D2D1::ColorF(r, g, b, a);
}
void ToHsv(D2D1_COLOR_F c, float* h, float* s, float* v) {
    const float mx = std::max({c.r, c.g, c.b}), mn = std::min({c.r, c.g, c.b}), d = mx - mn;
    *v = mx;
    *s = mx > 0 ? d / mx : 0;
    float hh = 0;
    if (d > 1e-5f) {
        if (mx == c.r) hh = std::fmod((c.g - c.b) / d, 6.0f);
        else if (mx == c.g) hh = (c.b - c.r) / d + 2;
        else hh = (c.r - c.g) / d + 4;
    }
    *h = hh * 60.0f;
}

// ---------------------------------------------------------------------------------------------------------------
// The canvas: a copy of the renderer's frame that mockup effects are painted on.
struct Canvas {
    ComPtr<ID2D1Factory> factory;
    ComPtr<ID2D1DCRenderTarget> rt;
    ComPtr<IDWriteFactory> dw;
    HDC dc = nullptr;
    HBITMAP bmp = nullptr;
    uint8_t* bits = nullptr;
    int w = 0, h = 0;

    bool Init() {
        if (FAILED(D2D1CreateFactory(D2D1_FACTORY_TYPE_SINGLE_THREADED, factory.GetAddressOf()))) return false;
        if (FAILED(DWriteCreateFactory(DWRITE_FACTORY_TYPE_SHARED, __uuidof(IDWriteFactory),
                                       reinterpret_cast<IUnknown**>(dw.GetAddressOf())))) return false;
        const D2D1_RENDER_TARGET_PROPERTIES props = D2D1::RenderTargetProperties(
            D2D1_RENDER_TARGET_TYPE_DEFAULT, D2D1::PixelFormat(DXGI_FORMAT_B8G8R8A8_UNORM, D2D1_ALPHA_MODE_PREMULTIPLIED));
        if (FAILED(factory->CreateDCRenderTarget(&props, rt.GetAddressOf()))) return false;
        dc = CreateCompatibleDC(nullptr);
        return dc != nullptr;
    }
    void Ensure(int W, int H) {
        if (W == w && H == h && bmp) return;
        if (bmp) DeleteObject(bmp);
        BITMAPINFO bi = {};
        bi.bmiHeader.biSize = sizeof(bi.bmiHeader);
        bi.bmiHeader.biWidth = W;
        bi.bmiHeader.biHeight = -H;
        bi.bmiHeader.biPlanes = 1;
        bi.bmiHeader.biBitCount = 32;
        void* p = nullptr;
        bmp = CreateDIBSection(dc, &bi, DIB_RGB_COLORS, &p, nullptr, 0);
        SelectObject(dc, bmp);
        bits = static_cast<uint8_t*>(p);
        w = W, h = H;
    }
    bool CopyFrom(Renderer& r) {
        GdiFlush();
        DIBSECTION dib = {};
        if (!GetObjectW(r.FrameBitmap(), sizeof(dib), &dib) || !dib.dsBm.bmBits) return false;
        Ensure(r.FrameWidth(), r.FrameHeight());
        const size_t stride = size_t(dib.dsBm.bmWidthBytes);
        for (int y = 0; y < h; ++y) {
            memcpy(bits + size_t(y) * w * 4, static_cast<const uint8_t*>(dib.dsBm.bmBits) + y * stride, size_t(w) * 4);
        }
        return true;
    }
    // Premultiplied pixel, read back as straight colour.
    D2D1_COLOR_F At(int x, int y) const {
        x = std::clamp(x, 0, w - 1), y = std::clamp(y, 0, h - 1);
        const uint8_t* p = bits + (size_t(y) * w + x) * 4;
        const float a = p[3] / 255.0f;
        if (a <= 0) return D2D1::ColorF(0, 0, 0, 0);
        return D2D1::ColorF(p[2] / 255.0f / a, p[1] / 255.0f / a, p[0] / 255.0f / a, a);
    }
    // Erases a strip: rows [y0, y1) of columns [x0, x1) become a blend of the rows just above and below it.
    void Heal(int x0, int x1, int y0, int y1) {
        x0 = std::clamp(x0, 0, w), x1 = std::clamp(x1, 0, w);
        y0 = std::clamp(y0, 1, h - 2), y1 = std::clamp(y1, y0 + 1, h - 1);
        const uint8_t* above = bits + size_t(y0 - 1) * w * 4;
        const uint8_t* below = bits + size_t(y1) * w * 4;
        for (int y = y0; y < y1; ++y) {
            const float k = float(y - y0 + 1) / float(y1 - y0 + 1);
            uint8_t* row = bits + size_t(y) * w * 4;
            for (int x = x0 * 4; x < x1 * 4; ++x) row[x] = uint8_t(above[x] + (below[x] - above[x]) * k + 0.5f);
        }
    }
    bool Save(const std::wstring& file) const {
        BitmapPixels px;
        px.width = UINT(w), px.height = UINT(h);
        px.bgra.resize(size_t(w) * h * 4);
        for (size_t i = 0; i < size_t(w) * h; ++i) {
            const uint8_t* s = bits + i * 4;
            uint8_t* d = px.bgra.data() + i * 4;
            const uint8_t a = s[3];
            for (int c = 0; c < 3; ++c) d[c] = a ? uint8_t(std::min(255, s[c] * 255 / a)) : 0;
            d[3] = a;
        }
        return WritePngFile(px, file);
    }
};

// What a mockup can draw with: the target, brushes, text, and where the pill is.
struct Draw {
    Canvas& c;
    ID2D1RenderTarget* rt;
    float s;             // the island's size scale
    D2D1_RECT_F pill;    // the pill, in frame pixels
    float radius;        // its corner radius
    D2D1_COLOR_F accent; // the album accent the island uses

    ComPtr<ID2D1SolidColorBrush> Brush(D2D1_COLOR_F col) const {
        ComPtr<ID2D1SolidColorBrush> b;
        rt->CreateSolidColorBrush(col, b.GetAddressOf());
        return b;
    }
    void Circle(D2D1_POINT_2F p, float r, D2D1_COLOR_F col) const {
        rt->FillEllipse(D2D1::Ellipse(p, r, r), Brush(col).Get());
    }
    void Ring(D2D1_POINT_2F p, float r, float width, D2D1_COLOR_F col) const {
        rt->DrawEllipse(D2D1::Ellipse(p, r, r), Brush(col).Get(), width);
    }
    void Glow(D2D1_POINT_2F p, float r, D2D1_COLOR_F col) const {
        D2D1_GRADIENT_STOP stops[] = {{0.0f, col}, {0.45f, WithA(col, col.a * 0.35f)}, {1.0f, WithA(col, 0.0f)}};
        ComPtr<ID2D1GradientStopCollection> sc;
        rt->CreateGradientStopCollection(stops, 3, sc.GetAddressOf());
        ComPtr<ID2D1RadialGradientBrush> b;
        rt->CreateRadialGradientBrush(D2D1::RadialGradientBrushProperties(p, D2D1::Point2F(), r, r), sc.Get(), b.GetAddressOf());
        rt->FillEllipse(D2D1::Ellipse(p, r, r), b.Get());
    }
    void RoundRect(D2D1_RECT_F r, float rad, D2D1_COLOR_F col) const {
        rt->FillRoundedRectangle(D2D1::RoundedRect(r, rad, rad), Brush(col).Get());
    }
    void RoundRectStroke(D2D1_RECT_F r, float rad, D2D1_COLOR_F col, float width) const {
        rt->DrawRoundedRectangle(D2D1::RoundedRect(r, rad, rad), Brush(col).Get(), width);
    }
    ComPtr<IDWriteTextFormat> Font(float px, DWRITE_FONT_WEIGHT weight = DWRITE_FONT_WEIGHT_SEMI_BOLD,
                                   const wchar_t* family = L"Segoe UI Variable Display",
                                   DWRITE_FONT_STYLE style = DWRITE_FONT_STYLE_NORMAL) const {
        ComPtr<IDWriteTextFormat> f;
        c.dw->CreateTextFormat(family, nullptr, weight, style, DWRITE_FONT_STRETCH_NORMAL, px * s, L"",
                               f.GetAddressOf());
        f->SetWordWrapping(DWRITE_WORD_WRAPPING_NO_WRAP);
        return f;
    }
    void Text(const std::wstring& t, D2D1_RECT_F r, IDWriteTextFormat* f, D2D1_COLOR_F col,
              DWRITE_TEXT_ALIGNMENT align = DWRITE_TEXT_ALIGNMENT_LEADING) const {
        f->SetTextAlignment(align);
        f->SetParagraphAlignment(DWRITE_PARAGRAPH_ALIGNMENT_CENTER);
        rt->DrawTextW(t.c_str(), UINT32(t.size()), f, r, Brush(col).Get());
    }
    float TextWidth(const std::wstring& t, IDWriteTextFormat* f) const {
        ComPtr<IDWriteTextLayout> l;
        c.dw->CreateTextLayout(t.c_str(), UINT32(t.size()), f, 4000, 200, l.GetAddressOf());
        DWRITE_TEXT_METRICS m = {};
        l->GetMetrics(&m);
        return m.widthIncludingTrailingWhitespace;
    }
    // A mouse pointer with its tip at p.
    void Cursor(D2D1_POINT_2F p, bool pressed = false) const {
        const float k = s * (pressed ? 0.9f : 1.0f);
        const D2D1_POINT_2F pts[] = {{0, 0}, {0, 17}, {4.2f, 13.2f}, {7, 19.5f}, {9.6f, 18.4f}, {6.9f, 12.3f}, {12.2f, 12.3f}};
        ComPtr<ID2D1PathGeometry> g;
        c.factory->CreatePathGeometry(g.GetAddressOf());
        ComPtr<ID2D1GeometrySink> sink;
        g->Open(sink.GetAddressOf());
        sink->BeginFigure(D2D1::Point2F(p.x + pts[0].x * k, p.y + pts[0].y * k), D2D1_FIGURE_BEGIN_FILLED);
        for (size_t i = 1; i < std::size(pts); ++i) sink->AddLine(D2D1::Point2F(p.x + pts[i].x * k, p.y + pts[i].y * k));
        sink->EndFigure(D2D1_FIGURE_END_CLOSED);
        sink->Close();
        rt->FillGeometry(g.Get(), Brush(D2D1::ColorF(1, 1, 1)).Get());
        rt->DrawGeometry(g.Get(), Brush(D2D1::ColorF(0, 0, 0)).Get(), 1.1f * s);
    }
};

// ---------------------------------------------------------------------------------------------------------------
// A made-up album cover (the same dusk sky as the README pictures) and a made-up song with a clear structure.
PixelsRef CoverArt() {
    static PixelsRef cached;
    if (cached) return cached;
    BitmapPixels px;
    px.width = px.height = 256;
    px.bgra.resize(256 * 256 * 4);
    for (int y = 0; y < 256; ++y) {
        for (int x = 0; x < 256; ++x) {
            const float t = y / 255.0f;
            float r = 255 * (1 - t) * 0.98f + 60 * t, g = 120 * (1 - t) + 30 * t, b = 90 * (1 - t) + 140 * t;
            if (y > 170) { r *= 0.25f; g *= 0.3f; b = 70 + 30 * std::sin(x * 0.3f + y * 0.7f); }
            const float dx = x - 150.0f, dy = y - 150.0f;
            if (dx * dx + dy * dy < 34 * 34 && y <= 170) { r = 255; g = 214; b = 120; }
            uint8_t* p = px.bgra.data() + (size_t(y) * 256 + x) * 4;
            p[0] = uint8_t(std::clamp(b, 0.0f, 255.0f)), p[1] = uint8_t(std::clamp(g, 0.0f, 255.0f));
            p[2] = uint8_t(std::clamp(r, 0.0f, 255.0f)), p[3] = 255;
        }
    }
    std::vector<uint8_t> png;
    BitmapPixels decoded;
    if (EncodePngBytes(px.width, px.height, px.bgra, &png) && DecodeImageBytesToPixels(png, &decoded)) px = std::move(decoded);
    px.generation = ++g_artGenerationCounter;
    cached = PixelsRef(std::move(px));
    return cached;
}

struct SongLine {
    int64_t ms;
    const wchar_t* text;
};
// Verse, chorus, verse, chorus, bridge, chorus: what the Song Map would find from the repeats.
const std::vector<SongLine>& Lyrics() {
    static const std::vector<SongLine> v = {
        {8000, L"Streetlights hum a quiet tune"},       {11200, L"We were dancing on the roof"},
        {14400, L"Paper lanterns, burning slow"},       {17600, L"Every one a wish we never told"},
        {22000, L"Hold on, hold on to the afterglow"},  {25200, L"Don't let the morning take it slow"},
        {28400, L"I'm never going back (no, no)"},      {31600, L"Hold on, hold on to the afterglow"},
        {35000, L""},
        {40000, L"Morning comes and takes it all away"}, {43200, L"Still I hear you say"},
        {46400, L"Paper lanterns in the rain"},          {49000, L"Every one a wish I'd make again"},
        {52000, L"Hold on, hold on to the afterglow"},  {55200, L"Don't let the morning take it slow"},
        {58400, L"I'm never going back (no, no)"},      {61600, L"Hold on, hold on to the afterglow"},
        {65000, L""},
        {70000, L"And the city lights keep falling"},   {73200, L"Like the rain upon the window glass"},
        {77000, L""},
        {82000, L"Hold on, hold on to the afterglow"},  {85200, L"Don't let the morning take it slow"},
        {88400, L"I'm never going back (no, no)"},      {91600, L"Hold on, hold on to the afterglow"},
        {95000, L""},
    };
    return v;
}
constexpr double kSongMs = 100'000.0;

// The song at posMs (the clock stands still there; each frame makes a new one). `blankLyrics` swaps the text of
// every line for an invisible glyph, so a mockup can draw its own lyrics in the pill.
SharedState Song(double posMs, bool blankLyrics = false, float level = 0.85f) {
    SharedState st;
    MediaSnapshot& m = st.media;
    m.available = true;
    m.playing = true;
    m.title = L"Paper Lanterns";
    m.artist = L"The Night Shift";
    m.sourceName = L"Spotify";
    m.art = CoverArt();
    m.artGeneration = m.art->generation;
    m.endTicks = int64_t(kSongMs) * 10000;
    m.clock.anchorMs = posMs;
    m.clock.anchorSec = 1e12;
    m.clock.playing = true;
    m.clock.durationMs = kSongMs;
    m.positionTicks = int64_t(posMs) * 10000;
    std::vector<LyricsLine> v;
    for (const SongLine& l : Lyrics()) {
        LyricsLine x;
        x.timeMs = l.ms;
        x.text = blankLyrics && *l.text ? L"⠀" : l.text;
        v.push_back(x);
    }
    st.lyrics.hasData = true;
    st.lyrics.synced = true;
    st.lyrics.matchedTitle = m.title;
    st.lyrics.matchedArtist = m.artist;
    st.lyrics.lines = LyricsLines(std::move(v));
    for (auto& w : st.waveform) w = level;
    st.waveformWrite = st.waveform.size();
    return st;
}

// A song with no lyrics: the collapsed pill shows the title.
SharedState PlainSong(double posMs, float level) {
    SharedState st = Song(posMs, false, level);
    st.lyrics = {};
    return st;
}

// ---------------------------------------------------------------------------------------------------------------
// One frame of a mockup: what the island shows, and what is painted on top.
struct Frame {
    SharedState state;
    bool expanded = false;     // the media card instead of the pill
    bool lyricsPill = false;   // the wide pill that carries lyrics
    float scaleW = 1.0f, scaleH = 1.0f;  // squash and stretch of the pill
    std::function<void(Draw&)> paint;    // drawn after the island
    std::function<void(Canvas&, const Draw&)> erase;  // pixel work before painting
    std::function<void(double t, double at)> before;  // before each render: what the island hears (real scenes)
    // Any island, not only the media one (the QoL mockups): its kind, a size of its own (logical px, 0 = the
    // kind's own), the expanded idle tab, and whether the pointer is over it.
    IslandKind kind = IslandKind::Media;
    float width = 0.0f, height = 0.0f;
    int idleTab = -1;
    bool hover = false;
    double nowShift = 0.0;  // added to the clock this frame (a scene can freeze or skip time for the island)
};
using Scene = std::function<Frame(double t)>;

struct Recorder {
    Renderer& r;
    Canvas& c;
    std::wstring root;
    int failed = 0;

    // Records `seconds` of the scene at `fps` into <root>\<name>\NNNN.png.
    void Record(const std::wstring& name, double seconds, const Scene& scene, double fps = 30.0) {
        Settings s = GetSettingsCopy();
        const std::filesystem::path dir = std::filesystem::path(root) / name;
        std::error_code ec;
        std::filesystem::remove_all(dir, ec);
        std::filesystem::create_directories(dir);
        double now = NowSeconds();
        const auto renderAt = [&](const Frame& f, double at, double t) -> Draw {
            if (f.before) f.before(t, at);
            s = GetSettingsCopy();  // a scene may change a setting as it goes (a theme picked from the island)
            g_pinnedExpanded = f.expanded;
            at += f.nowShift;
            float w, h;
            Activity a{f.kind, 0, 0};
            if (f.kind == IslandKind::Media && f.expanded) {
                g_idleTab = f.idleTab >= 0 ? f.idleTab : MediaTabIndex(s);
                a = Activity{IslandKind::Media, MediaLayout::kExpandedWidth * s.sizeScale, MediaExpandedHeight(s) * s.sizeScale};
            } else if (f.expanded) {
                g_idleTab = std::max(0, f.idleTab);
                a = Activity{f.kind, 380.0f * s.sizeScale, 184.0f * s.sizeScale};
            } else {
                a = ActivityForKind(f.kind, s, f.state);
                if (f.kind == IslandKind::Media && f.lyricsPill) a.width = kCollapsedLyricsWidth * s.sizeScale;
                if (f.kind == IslandKind::Idle) a.width = r.MeasureIdleStrip(f.state, s, at).totalWidth * s.sizeScale;
            }
            if (f.width > 0.0f) a.width = f.width * s.sizeScale;
            if (f.height > 0.0f) a.height = f.height * s.sizeScale;
            w = a.width * f.scaleW;
            h = a.height * f.scaleH;
            r.Render(f.state, s, a, std::nullopt, w, h, 0.0f, f.expanded || f.hover, f.expanded, at);
            const StageLayout st = ComputeStageLayout(s, w, h);
            const D2D1_RECT_F pill = D2D1::RectF(st.pillLeft, st.pillTop, st.pillLeft + w, st.pillTop + h);
            const D2D1_COLOR_F accent = f.state.media.art ? f.state.media.art->sampledAccent : D2D1::ColorF(0x4cc9f0);
            return Draw{c, c.rt.Get(), s.sizeScale, pill, f.expanded ? std::min(h * 0.5f, 44.0f) : h * 0.5f, accent};
        };
        // Settle the springs first.
        const Frame first = scene(0.0);
        for (int i = 0; i < 90; ++i) {
            now += 1.0 / 60.0;
            renderAt(first, now, 0.0);
        }
        const int frames = int(seconds * fps + 0.5);
        for (int i = 0; i < frames; ++i) {
            const double t = i / fps;
            // Render at 60 Hz so the island's own springs move as they do live; keep every other frame.
            renderAt(scene(std::max(0.0, t - 0.5 / fps)), now + t - 0.5 / fps, std::max(0.0, t - 0.5 / fps));
            const Frame f = scene(t);
            Draw d = renderAt(f, now + t, t);
            if (!c.CopyFrom(r)) { ++failed; return; }
            if (f.erase) f.erase(c, d);
            if (f.paint) {
                const RECT rc = {0, 0, c.w, c.h};
                c.rt->BindDC(c.dc, &rc);
                c.rt->BeginDraw();
                c.rt->SetTransform(D2D1::Matrix3x2F::Identity());
                f.paint(d);
                if (FAILED(c.rt->EndDraw())) ++failed;
            }
            wchar_t file[32];
            swprintf_s(file, L"%04d.png", i);
            if (!c.Save((dir / file).wstring())) ++failed;
        }
        wprintf(L"recorded %ls (%d frames)\n", name.c_str(), frames);
    }
};
}  // namespace
