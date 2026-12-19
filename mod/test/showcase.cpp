// Pictures of the island for the README and for checking a UI change: the mod's real renderer draws scenes made
// of sample data into memory, and each is saved as a PNG. Nothing is shown on screen and no clipboard, phone or
// network is touched.
//   build\showcase.exe <mod .wh.cpp> <out dir> [scene ...]      (no scene names: all of them)
// The mod is compiled into this file (one translation unit), because its code lives in an anonymous namespace.
#include "host/host_api.h"

#include "../dynamic-island-for-windows.wh.cpp"

#include <filesystem>
#include <fstream>
#include <map>

namespace {

std::map<std::wstring, std::wstring> g_hostSettings;
std::map<std::wstring, int> g_hostValues;
std::wstring g_hostDir;
std::wstring g_fixtureDir;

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

// The defaults from the mod's own ==WindhawkModSettings== block, as Windhawk would hand them over.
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
size_t Wh_GetStringValue(PCWSTR, PWSTR stringBuffer, size_t bufferChars) {
    if (stringBuffer && bufferChars) stringBuffer[0] = L'\0';
    return 0;
}
BOOL Wh_SetStringValue(PCWSTR, PCWSTR) { return TRUE; }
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

// A made-up screenshot: a dark window with a title bar, a sidebar and a few coloured blocks.
PixelsRef FakeShot(UINT w, UINT h, uint32_t tint) {
    BitmapPixels px;
    px.width = w;
    px.height = h;
    px.bgra.assign(size_t(w) * h * 4, 255);
    const auto put = [&](UINT x, UINT y, uint32_t rgb) {
        uint8_t* p = px.bgra.data() + (size_t(y) * w + x) * 4;
        p[0] = uint8_t(rgb), p[1] = uint8_t(rgb >> 8), p[2] = uint8_t(rgb >> 16), p[3] = 255;
    };
    for (UINT y = 0; y < h; ++y) {
        for (UINT x = 0; x < w; ++x) {
            uint32_t c = 0x1c1f26;
            if (y < h / 9) c = 0x2a2e38;                                   // title bar
            else if (x < w / 4) c = 0x23262e;                              // sidebar
            else if (y > h / 4 && y < h / 2 && x > w / 3 && x < w * 9 / 10) c = tint;  // a card
            else if (y > h * 3 / 5 && y < h * 2 / 3 && x > w / 3 && x < w * 3 / 4) c = 0x5b6170;  // a line of text
            else if (y > h * 3 / 4 && y < h * 4 / 5 && x > w / 3 && x < w * 3 / 5) c = 0x4a4f5c;
            put(x, y, c);
        }
    }
    px.generation = ++g_artGenerationCounter;
    return PixelsRef(std::move(px));
}

ClipRow TextRow(uint64_t id, const wchar_t* text, const wchar_t* app, int64_t ago, bool sent = false) {
    ClipRow r;
    r.item.id = id;
    r.item.text = text;
    r.item.app = app;
    r.item.at = int64_t(time(nullptr)) - ago;
    r.item.sent = sent;
    return r;
}

ClipRow ImageRow(uint64_t id, const wchar_t* app, int64_t ago, uint32_t tint, bool sent = false) {
    ClipRow r;
    r.item.id = id;
    r.item.kind = ClipCore::ClipKind::Image;
    r.item.app = app;
    r.item.at = int64_t(time(nullptr)) - ago;
    r.item.sent = sent;
    r.thumb = FakeShot(96, 54, tint);
    return r;
}

ClipRow FilesRow(uint64_t id, std::vector<std::wstring> paths, int64_t ago) {
    ClipRow r;
    r.item.id = id;
    r.item.kind = ClipCore::ClipKind::Files;
    r.item.paths = std::move(paths);
    r.item.at = int64_t(time(nullptr)) - ago;
    r.thumb = ClipHistory::FileIcon(r.item.paths[0]);
    return r;
}

FileTrayItem TrayFile(const wchar_t* path, uint64_t size, bool selected = false) {
    FileTrayItem item;
    item.path = path;
    item.name = BaseNameFromPath(path);
    item.sizeBytes = size;
    item.icon = ClipHistory::FileIcon(path);
    item.selected = selected;
    return item;
}

FileTrayItem TrayText(const wchar_t* text, bool selected = false) {
    FileTrayItem item;
    item.isText = true;
    item.text = text;
    item.name = text;
    item.selected = selected;
    return item;
}

bool SaveFrame(Renderer& r, const std::wstring& file);

// Draws the expanded idle island on `tab` for a second of animation, then saves the frame (straight alpha).
bool Shoot(Renderer& r, SharedState& state, int tab, const std::wstring& file) {
    const Settings s = GetSettingsCopy();
    g_idleTab = tab;
    g_pinnedExpanded = true;
    const Activity idle{IslandKind::Idle, 380.0f * s.sizeScale, 184.0f * s.sizeScale};
    double now = NowSeconds();
    for (int i = 0; i < 90; ++i) {
        now += 1.0 / 60.0;
        r.Render(state, s, idle, std::nullopt, idle.width, idle.height, 0.0f, true, true, now);
        Sleep(4);
    }
    return SaveFrame(r, file);
}

// Saves the frame last drawn (straight alpha).
bool SaveFrame(Renderer& r, const std::wstring& file) {
    DIBSECTION dib = {};
    if (!GetObjectW(r.FrameBitmap(), sizeof(dib), &dib) || !dib.dsBm.bmBits) return false;
    BitmapPixels px;
    px.width = UINT(r.FrameWidth());
    px.height = UINT(r.FrameHeight());
    const size_t stride = size_t(dib.dsBm.bmWidthBytes);
    px.bgra.resize(size_t(px.width) * px.height * 4);
    for (UINT y = 0; y < px.height; ++y) {
        const uint8_t* src = static_cast<const uint8_t*>(dib.dsBm.bmBits) + y * stride;
        uint8_t* dst = px.bgra.data() + size_t(y) * px.width * 4;
        for (UINT x = 0; x < px.width; ++x) {
            const uint8_t a = src[x * 4 + 3];
            for (int c = 0; c < 3; ++c) dst[x * 4 + c] = a ? uint8_t(std::min(255, src[x * 4 + c] * 255 / a)) : 0;
            dst[x * 4 + 3] = a;
        }
    }
    const bool ok = WritePngFile(px, file);
    wprintf(L"%ls %ls\n", ok ? L"saved" : L"FAILED", file.c_str());
    return ok;
}


// Draws the island collapsed, showing what the mod itself would pick for this state (a pill, a card), and saves it.
bool ShootPill(Renderer& r, const SharedState& state, const std::wstring& file) {
    const Settings s = GetSettingsCopy();
    g_pinnedExpanded = false;
    double now = NowSeconds();
    const std::vector<IslandKind> kinds = ChooseActivities(state, s, now);
    const Activity primary = ActivityForKind(kinds[0], s, state);
    std::optional<Activity> secondary;
    if (kinds.size() >= 2 && primary.kind != IslandKind::DropPair) secondary = ActivityForKind(kinds[1], s, state);
    const float w = primary.width + (secondary ? secondary->width + 12.0f * s.sizeScale : 0.0f);
    const float h = secondary ? std::max(primary.height, secondary->height) : primary.height;
    for (int i = 0; i < 90; ++i) {
        now += 1.0 / 60.0;
        r.Render(state, s, primary, secondary, w, h, 0.0f, false, false, now);
        Sleep(4);
    }
    return SaveFrame(r, file);
}

std::string ReadFixture(const wchar_t* name) {
    std::ifstream in{std::filesystem::path(g_fixtureDir) / name, std::ios::binary};
    return std::string(std::istreambuf_iterator<char>(in), std::istreambuf_iterator<char>());
}

TrafficCollect::Item Download(const std::wstring& file, const wchar_t* source, const wchar_t* where, double rate, double total,
                              float progress, double eta, double startedAgo) {
    TrafficCollect::Item it;
    it.id = TrafficCollect::Id(file);
    it.title = TransferCore::DisplayTitle(file);
    const TransferCore::Title t = TransferCore::CleanTitle(file);
    it.category = TransferCore::CategoryOf(file, t);
    it.seed = TransferCore::NameHash(t.text);
    it.monogram = t.monogram;
    it.extension = TransferCore::ExtensionOf(file);
    it.source = source;
    it.where = where;
    it.rate = rate;
    it.total = total;
    it.done = total > 0 && progress >= 0 ? total * progress : -1.0;
    it.progress = progress;
    it.etaSeconds = eta;
    it.startedAt = NowSeconds() - startedAgo;
    return it;
}

BluetoothListedDevice Buds() {
    BluetoothListedDevice d;
    d.name = L"Galaxy Buds2 Pro";
    d.category = BluetoothDeviceCategory::Headphones;
    d.battery = 80;
    d.driver = L"galaxy-buds";
    BluetoothDeviceDetail& x = d.detail;
    x.valid = true;
    x.left = 82;
    x.right = 79;
    x.caseLevel = 64;
    x.charging = 4;
    x.placementLeft = x.placementRight = 1;
    x.noise = 1;
    x.noiseModes = 7;
    x.eq = 1;
    x.eqValues = {0, 1, 2, 3, 4, 5, 7};
    x.eqNames = {L"Balanced", L"Bass boost", L"Smooth", L"Dynamic", L"Clear", L"Treble boost", L"Custom"};  // as the buds report
    x.eqCurves = {{0, 0, 0, 0, 0, 0, 0, 0, 0},   {6, 5, 3, 1, 0, 0, 0, 0, 0},     {2, 1, 0, -1, -1, 0, 1, 1, 0},
                  {4, 3, 1, 0, -1, 0, 2, 3, 3}, {-1, -1, 0, 1, 2, 3, 3, 2, 1},   {0, 0, 0, 0, 0, 2, 4, 5, 6},
                  {3, 2, 0, 0, 1, 1, 2, 1, 0}};
    x.hasFind = true;
    x.hasTouchLock = true;
    return d;
}

BluetoothListedDevice Plain(const wchar_t* name, BluetoothDeviceCategory c, int battery) {
    BluetoothListedDevice d;
    d.name = name;
    d.category = c;
    d.battery = battery;
    return d;
}
// A made-up album cover: a dusk sky over a dark sea, with a low sun.
PixelsRef CoverArt() {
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
    // Through the mod's own decoder, so the accent it samples from album art is set as on a real PC.
    std::vector<uint8_t> png;
    BitmapPixels decoded;
    if (EncodePngBytes(px.width, px.height, px.bgra, &png) && DecodeImageBytesToPixels(png, &decoded)) {
        px = std::move(decoded);
    }
    px.generation = ++g_artGenerationCounter;
    return PixelsRef(std::move(px));
}

// A playing song with made-up synced lyrics, frozen at posMs.
SharedState SongAt(int64_t posMs, bool words = false) {
    SharedState st;
    MediaSnapshot& m = st.media;
    m.available = true;
    m.playing = true;
    m.title = L"Paper Lanterns";
    m.artist = L"The Night Shift";
    m.sourceName = L"Spotify";
    m.art = CoverArt();
    m.artGeneration = m.art->generation;
    m.endTicks = 214'000LL * 10000;
    m.clock.anchorMs = double(posMs);
    m.clock.anchorSec = 1e12;  // the clock stands still at posMs
    m.clock.playing = true;
    m.clock.durationMs = 214'000.0;
    m.positionTicks = posMs * 10000;
    std::vector<LyricsLine> v;
    const std::pair<int64_t, const wchar_t*> text[] = {
        {12000, L"Streetlights hum a quiet tune"},
        {15200, L"We were dancing on the roof"},
        {18400, L"Paper lanterns, burning slow"},
        {21900, L"Every one a wish we never told"},
        {26100, L"Hold on, hold on to the afterglow"},
        {30000, L""},
        {38000, L"Morning comes and takes it all away"},
        {42200, L"Still I hear you say"},
        {44500, L"And the city lights keep falling like the rain upon the window glass"},
        {50500, L"Paper lanterns"},
    };
    for (const auto& [t, x] : text) {
        LyricsLine l;
        l.timeMs = t;
        l.text = x;
        v.push_back(l);
    }
    if (words) {
        // Word stamps for "Every one a wish we never told".
        LyricsLine& l = v[3];
        const int64_t at[] = {21900, 22300, 22650, 22800, 23300, 23600, 24100};
        size_t pos = 0;
        for (int64_t t : at) {
            LyricsWord w;
            w.startMs = t;
            w.charStart = uint32_t(pos);
            l.words.push_back(w);
            pos = l.text.find(L' ', pos);
            pos = pos == std::wstring::npos ? l.text.size() : pos + 1;
        }
        l.endMs = 25300;
    }
    st.lyrics.hasData = true;
    st.lyrics.synced = true;
    st.lyrics.matchedTitle = m.title;
    st.lyrics.matchedArtist = m.artist;
    st.lyrics.lines = LyricsLines(std::move(v));
    for (auto& w : st.waveform) w = 0.85f;  // loud music, for the border pulse
    st.waveformWrite = st.waveform.size();
    return st;
}

// The collapsed media pill carrying lyrics (as wide as the island makes it).
bool ShootLyricsPill(Renderer& r, const SharedState& state, const std::wstring& file) {
    const Settings s = GetSettingsCopy();
    g_pinnedExpanded = false;
    Activity a = ActivityForKind(IslandKind::Media, s, state);
    a.width = kCollapsedLyricsWidth * s.sizeScale;
    double now = NowSeconds();
    for (int i = 0; i < 90; ++i) {
        now += 1.0 / 60.0;
        r.Render(state, s, a, std::nullopt, a.width, a.height, 0.0f, false, false, now);
        Sleep(4);
    }
    return SaveFrame(r, file);
}

// The expanded media card (full lyrics view when g_immersiveLyrics is on).
bool ShootMedia(Renderer& r, const SharedState& state, const std::wstring& file) {
    const Settings s = GetSettingsCopy();
    g_pinnedExpanded = true;
    g_idleTab = MediaTabIndex(s);
    const float h = MediaExpandedHeight(s);
    const Activity media{IslandKind::Media, MediaLayout::kExpandedWidth * s.sizeScale, h * s.sizeScale};
    double now = NowSeconds();
    for (int i = 0; i < 90; ++i) {
        now += 1.0 / 60.0;
        r.Render(state, s, media, std::nullopt, media.width, media.height, 0.0f, true, true, now);
        Sleep(4);
    }
    return SaveFrame(r, file);
}
// The expanded media view on the Lyrics tab.
bool ShootLyricsTab(Renderer& r, const SharedState& state, const std::wstring& file) {
    const Settings s = GetSettingsCopy();
    g_pinnedExpanded = true;
    g_lyricsTabAvailable = true;
    g_idleTab = LyricsTabIndex(s);
    const float h = MediaExpandedHeight(s);
    const Activity media{IslandKind::Media, MediaLayout::kExpandedWidth * s.sizeScale, h * s.sizeScale};
    double now = NowSeconds();
    for (int i = 0; i < 90; ++i) {
        now += 1.0 / 60.0;
        r.Render(state, s, media, std::nullopt, media.width, media.height, 0.0f, true, true, now);
        Sleep(4);
    }
    return SaveFrame(r, file);
}
}  // namespace

int wmain(int argc, wchar_t** argv) {
    if (argc < 3) {
        fwprintf(stderr, L"usage: showcase <mod.wh.cpp> <out dir> [scene ...]\n");
        return 2;
    }
    SetProcessDpiAwarenessContext(DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2);
    g_hostDir = argv[2];
    CreateDirectoryW(g_hostDir.c_str(), nullptr);
    LoadDefaults(argv[1]);
    g_hostSettings[L"Appearance.SizeScale"] = L"2.0";       // twice the size, for sharp pictures
    g_hostSettings[L"Appearance.AutoDpiScale"] = L"false";
    g_hostSettings[L"Modules.FileTrayModule"] = L"true";
    g_hostSettings[L"Modules.ClipboardTab"] = L"true";
    for (const wchar_t* on : {L"Modules.IslandDrop", L"Modules.IslandDropPhoneBattery", L"Modules.BluetoothTab", L"Modules.BluetoothDrivers",
                              L"Modules.BluetoothShowBattery", L"Modules.Weather", L"Modules.AirQuality", L"Modules.Transfers"}) {
        g_hostSettings[on] = L"true";
    }
    g_fixtureDir = (std::filesystem::path(argv[0]).parent_path().parent_path() / L"fixtures").wstring();
    CoInitializeEx(nullptr, COINIT_APARTMENTTHREADED);
    LoadSettings();
    const Settings settings = GetSettingsCopy();

    Renderer r;
    if (!r.Initialize(nullptr)) {
        fwprintf(stderr, L"the renderer didn't start\n");
        return 1;
    }
    std::set<std::wstring> wanted(argv + 3, argv + argc);
    const auto want = [&](const wchar_t* name) { return wanted.empty() || wanted.count(name) > 0; };
    const std::wstring out = g_hostDir + L"\\";
    int failed = 0;

    // The Clipboard tab: a morning's copies, the mouse on the second row.
    std::vector<ClipRow> rows = {
        TextRow(1, L"freeze", L"WindowsTerminal", 40),
        ImageRow(2, L"SnippingTool", 5 * 60, 0x3b82f6, true),
        TextRow(3, L"https://github.com/youraverageguy-123/island-drop/releases", L"chrome", 22 * 60, true),
        FilesRow(4, {L"C:\\Users\\me\\Documents\\Notes Folder-20261202.zip"}, 48 * 60),
        TextRow(5, L"git push -u origin island-clipboard\n", L"Code", 75 * 60),
        ImageRow(6, L"chrome", 2 * 3600 + 300, 0xf59e0b),
        FilesRow(7, {L"C:\\Users\\me\\Pictures\\Trip\\IMG_2041.jpg", L"C:\\Users\\me\\Pictures\\Trip\\IMG_2042.jpg",
                     L"C:\\Users\\me\\Pictures\\Trip\\IMG_2043.jpg"}, 3 * 3600),
    };
    SharedState state;
    state.clipRows = std::make_shared<const std::vector<ClipRow>>(rows);
    {
        std::lock_guard lock(g_stateMutex);
        g_clipRows = rows;
    }
    if (want(L"clipboard")) {
        g_clipFirst = 0;
        g_clipHoverRow = 1;
        g_clipHoverAction = -1;
        if (!Shoot(r, state, ClipboardTabIndex(settings), out + L"clipboard.png")) ++failed;
    }
    if (want(L"clipboard-picked")) {
        g_clipFirst = 0;
        g_clipHoverRow = -1;
        g_clipHoverAction = -4;
        state.clipSelected = {1, 3, 4};
        if (!Shoot(r, state, ClipboardTabIndex(settings), out + L"clipboard-picked.png")) ++failed;
        state.clipSelected.clear();
    }
    if (want(L"clipboard-scrolled")) {
        g_clipFirst = 3;
        g_clipHoverRow = 2;
        g_clipHoverAction = 1;
        g_clipFlashId = 5;
        g_clipFlashUntil = NowSeconds() + 60.0;
        if (!Shoot(r, state, ClipboardTabIndex(settings), out + L"clipboard-scrolled.png")) ++failed;
        g_clipFlashUntil = 0.0;
    }
    if (want(L"clipboard-empty")) {
        SharedState empty;
        g_clipHoverRow = -1;
        g_clipHoverAction = -1;
        if (!Shoot(r, empty, ClipboardTabIndex(settings), out + L"clipboard-empty.png")) ++failed;
    }

    // The File Tray: two items picked with Ctrl+click, the mouse on "send to phone".
    if (want(L"filetray")) {
        SharedState tray;
        tray.fileTrayItems = {
            TrayFile(L"C:\\Users\\me\\Documents\\Notes Folder-20261202.zip", 104'200'000ull),
            TrayText(L"https://github.com/youraverageguy-123/island-drop"),
            TrayFile(L"C:\\Users\\me\\AppData\\Island\\File Tray\\Pasted\\Image 2026-12-04 01-09-33.png", 1'480'000ull, true),
            TrayFile(L"C:\\Users\\me\\Downloads\\Assignment 3.pdf", 2'310'000ull, true),
        };
        g_hoveredFileTrayRow = -1;
        g_hoveredFileTrayAction = -4;
        if (!Shoot(r, tray, FileTrayTabIndex(settings), out + L"filetray.png")) ++failed;
        g_hoveredFileTrayAction = -1;
    }

    const double t0 = NowSeconds();
    WeatherSnapshot weather;
    AirQualitySnapshot air;
    {
        int offset = INT_MIN;
        WeatherData::ParseAirQuality(ReadFixture(L"openmeteo-aq-bangalore.json"), &air, &offset);
        WeatherData::ParseWttr(ReadFixture(L"wttr-bangalore.json"), false, offset, &weather);
        weather.city = L"Pune";
        weather.lastUpdated = t0;
        air.fetchedAt = t0;
    }

    // The expanded clock with the phone's battery (Island Drop).
    if (want(L"phone-battery")) {
        SharedState st;
        st.weather = weather;
        st.phone.battery = 78;
        st.phone.charging = true;
        st.phone.name = L"Galaxy S24";
        st.phone.at = t0;
        if (!Shoot(r, st, 0, out + L"phone-battery.png")) ++failed;
    }
    if (want(L"weather")) {
        SharedState st;
        st.weather = weather;
        st.airQuality = air;
        if (!Shoot(r, st, WeatherTabIndexIn(settings, false), out + L"weather.png")) ++failed;
    }
    if (want(L"air-quality")) {
        SharedState st;
        st.weather = weather;
        st.airQuality = air;
        if (!Shoot(r, st, WeatherTabIndexIn(settings, false) + 1, out + L"air-quality.png")) ++failed;
    }
    if (want(L"transfers")) {
        SharedState st;
        TrafficCollect::Snapshot& t = st.traffic;
        t.supported = true;
        t.items = {Download(L"blender-4.2.3-windows-x64.msi", L"Brave", L"Downloads", 14.1e6, 352e6, 0.62f, 19, 40),
                   Download(L"ubuntu-24.04.1-desktop-amd64.iso", L"Firefox", L"Downloads", 11.3e6, 6.1e9, 0.38f, 330, 200),
                   Download(L"Photos 2019-2025", L"File Explorer", L"to D:\\Backup", 182e6, 61e9, 0.81f, 62, 300)};
        t.items[2].phase = TransferCore::Phase::Copying;
        t.items[2].category = TransferCore::Category::Image;
        t.down = 25.4e6;
        for (int i = 0; i < 60; ++i) t.downHistory[size_t(i)] = float(18e6 + 8e6 * std::sin(i * 0.35) + 3e6 * std::sin(i * 1.7));
        t.history = 60;
        t.todayDown = 9'800'000'000ull;
        t.todayUp = 640'000'000ull;
        if (!Shoot(r, st, TransfersTabIndexIn(settings, false), out + L"transfers.png")) ++failed;
    }

    // Bluetooth: the tab, one pair of buds opened, and their equalizer.
    std::vector<BluetoothListedDevice> devices = {Buds(), Plain(L"MX Master 3S", BluetoothDeviceCategory::Mouse, 64),
                                                  Plain(L"WH-1000XM5", BluetoothDeviceCategory::Headphones, 55),
                                                  Plain(L"Keychron K2", BluetoothDeviceCategory::Keyboard, 31)};
    if (want(L"bluetooth-tab")) {
        SharedState st;
        st.bluetoothDevices = devices;
        g_btOpenDevice.clear();
        g_btEqOpen = false;
        if (!Shoot(r, st, BluetoothTabIndex(settings), out + L"bluetooth-tab.png")) ++failed;
    }
    if (want(L"buds")) {
        SharedState st;
        st.bluetoothDevices = devices;
        g_btOpenDevice = devices[0].name;
        g_btEqOpen = false;
        if (!Shoot(r, st, BluetoothTabIndex(settings), out + L"buds.png")) ++failed;
    }
    if (want(L"buds-eq")) {
        SharedState st;
        st.bluetoothDevices = devices;
        g_btOpenDevice = devices[0].name;
        g_btEqOpen = true;
        if (!Shoot(r, st, BluetoothTabIndex(settings), out + L"buds-eq.png")) ++failed;
        g_btOpenDevice.clear();
        g_btEqOpen = false;
    }

    // Pills.
    if (want(L"pill-bluetooth")) {
        SharedState st;
        st.bluetoothDevices = devices;
        BluetoothDeviceSnapshot& b = st.bluetoothDevice;
        b.active = true;
        b.connected = true;
        b.deviceName = devices[0].name;
        b.batteryPercent = 80;
        b.category = BluetoothDeviceCategory::Headphones;
        b.expiresAt = t0 + 600;
        if (!ShootPill(r, st, out + L"pill-bluetooth.png")) ++failed;
    }
    if (want(L"pill-bluetooth-low")) {
        SharedState st;
        BluetoothDeviceSnapshot& b = st.bluetoothDevice;
        b.active = true;
        b.connected = true;
        b.deviceName = devices[0].name;
        b.batteryPercent = 9;
        b.category = BluetoothDeviceCategory::Headphones;
        b.lowAlert = true;
        b.lowPart = L"Left bud";
        b.expiresAt = t0 + 600;
        if (!ShootPill(r, st, out + L"pill-bluetooth-low.png")) ++failed;
    }
    if (want(L"pill-mic-muted")) {
        SharedState st;
        st.micMute.active = true;
        st.micMute.muted = true;
        st.micMute.expiresAt = t0 + 600;
        if (!ShootPill(r, st, out + L"pill-mic-muted.png")) ++failed;
    }
    if (want(L"pill-clipboard")) {
        SharedState st;
        ClipboardSnapshot& c = st.clipboard;
        c.active = true;
        c.image = true;
        c.text = L"Image copied";
        c.appName = L"Snipping Tool";
        c.imagePreview = FakeShot(320, 180, 0x3b82f6);
        c.canSend = true;
        g_dropReady = true;   // paired: the pill offers "To phone"
        c.expiresAt = t0 + 600;
        if (!ShootPill(r, st, out + L"pill-clipboard.png")) ++failed;
    }
    if (want(L"pill-drop-received")) {
        SharedState st;
        DropSnapshot& d = st.drop;
        d.active = true;
        d.mode = DropMode::Received;
        d.title = L"Holiday photos.zip";
        d.subtitle = L"from phone \u00b7 24.6 MB";
        d.path = L"C:\\Users\\me\\Downloads\\Island\\Holiday photos.zip";
        d.expiresAt = t0 + 600;
        if (!ShootPill(r, st, out + L"pill-drop-received.png")) ++failed;
    }
    if (want(L"pill-drop-sending")) {
        SharedState st;
        DropSnapshot& d = st.drop;
        d.active = true;
        d.mode = DropMode::Sending;
        d.title = L"Assignment 3.pdf";
        d.subtitle = L"to phone \u00b7 2.3 MB";
        d.progress = 0.62f;
        d.expiresAt = t0 + 600;
        if (!ShootPill(r, st, out + L"pill-drop-sending.png")) ++failed;
    }
    if (want(L"pair-qr")) {
        SharedState st;
        IslandDropCore::QrCode qr;
        if (IslandDropCore::EncodeQr("https://island-relay.example.workers.dev/p#k3v9q2.Zx8mP4tLw7RfN2sQe5Ya", &qr)) {
            DropPairSnapshot& p = st.dropPair;
            p.active = true;
            p.size = qr.size;
            p.modules = std::make_shared<const std::vector<uint8_t>>(std::move(qr.modules));
            p.status = L"Waiting for your phone\u2026";
            p.expiresAt = t0 + 600;
            if (!ShootPill(r, st, out + L"pair-qr.png")) ++failed;
        } else {
            ++failed;
        }
    }
    // Lyrics: the full lyrics view (mid-line, word timing, a break) and the collapsed pill.
    g_hostSettings[L"Modules.MediaTabLyrics"] = L"true";
    g_hostSettings[L"Modules.Lyrics"] = L"true";
    LoadSettings();
    if (want(L"lyrics-view")) {
        g_immersiveLyrics = true;
        if (!ShootMedia(r, SongAt(23200), out + L"lyrics-view.png")) ++failed;
    }
    if (want(L"lyrics-view-words")) {
        g_immersiveLyrics = true;
        if (!ShootMedia(r, SongAt(23200, true), out + L"lyrics-view-words.png")) ++failed;
    }
    if (want(L"lyrics-view-break")) {
        g_immersiveLyrics = true;
        if (!ShootMedia(r, SongAt(33500), out + L"lyrics-view-break.png")) ++failed;
    }
    if (want(L"lyrics-tab")) {
        g_immersiveLyrics = false;
        if (!ShootLyricsTab(r, SongAt(23200, true), out + L"lyrics-tab.png")) ++failed;
    }
    if (want(L"lyrics-tab-plain")) {
        g_immersiveLyrics = false;
        SharedState st = SongAt(60000);
        st.lyrics.synced = false;
        if (!ShootLyricsTab(r, st, out + L"lyrics-tab-plain.png")) ++failed;
    }
    if (want(L"player")) {
        g_immersiveLyrics = false;
        g_hostSettings[L"Modules.SpotifyClientId"] = L"0123456789abcdef0123456789abcdef";
        LoadSettings();
        SharedState st = SongAt(23200);
        st.media.sourceAppUserModelId = L"Spotify.exe";
        SpotifyLike::g_signedIn = true;
        SpotifyLike::g_liked = 1;
        st.media.canShuffle = st.media.canRepeat = true;
        st.media.shuffle = true;
        st.media.repeat = 1;
        g_mediaCanShuffle = g_mediaCanRepeat = true;
        if (!ShootMedia(r, st, out + L"player.png")) ++failed;
        st.media.shuffle = false;
        st.media.repeat = 0;
        SpotifyLike::g_liked = 0;
        if (!ShootMedia(r, st, out + L"player-modes-off.png")) ++failed;
    }
    if (want(L"pill-lyrics")) {
        g_immersiveLyrics = false;
        g_hostValues[L"CollapsedLyrics"] = 1;
        LoadSettings();
        if (!ShootLyricsPill(r, SongAt(27600), out + L"pill-lyrics.png")) ++failed;
        if (!ShootLyricsPill(r, SongAt(47300), out + L"pill-lyrics-long.png")) ++failed;
        if (!ShootLyricsPill(r, SongAt(44700), out + L"pill-lyrics-long-start.png")) ++failed;
        if (!ShootLyricsPill(r, SongAt(46200), out + L"pill-lyrics-long-mid.png")) ++failed;
        g_hostValues[L"CollapsedLyrics"] = 0;
        LoadSettings();
    }
    return failed ? 1 : 0;
}
