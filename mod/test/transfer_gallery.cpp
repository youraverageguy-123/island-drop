// Renders the Transfers card (the mod's TransferUI code) in every layout it has, with sample views: one game with its
// Steam cover, a torrent and a browser file with generated posters, an upload, a deck, "+N", stalled on a metered
// connection, the list page, all quiet; then a poster for every category and the collapsed island's rings.
// run.mjs builds it:   build\transfer_gallery.exe <out.png>
// Real cover art and app icons are read from this PC when present (Steam's library cache, the apps' own exe icons);
// when they are missing the cards fall back to the generated posters and letter badges, as the island does.
#define WIN32_LEAN_AND_MEAN
#define NOMINMAX
#include <windows.h>
#include <d2d1.h>
#include <dwrite.h>
#include <wincodec.h>
#include <shobjidl.h>
#include <wrl/client.h>

#include <algorithm>
#include <array>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <cwchar>
#include <string>
#include <string_view>
#include <vector>

#include "build/sky_core.inc"
#include "build/sky_art.inc"
#include "build/sky_ui.inc"
#include "build/transfer_core.inc"
#include "build/transfer_ui.inc"

using Microsoft::WRL::ComPtr;
using TransferCore::Category;
using TransferCore::Phase;

static ComPtr<IWICImagingFactory> g_wic;
static ID2D1RenderTarget* g_rt = nullptr;
static std::vector<ComPtr<ID2D1Bitmap>> g_keep;

struct Loaded {
    ID2D1Bitmap* bitmap = nullptr;
    uint32_t tint = 0;
};

static Loaded FromWic(IWICBitmapSource* src) {
    Loaded out;
    ComPtr<IWICFormatConverter> conv;
    if (FAILED(g_wic->CreateFormatConverter(&conv)) ||
        FAILED(conv->Initialize(src, GUID_WICPixelFormat32bppPBGRA, WICBitmapDitherTypeNone, nullptr, 0, WICBitmapPaletteTypeCustom))) {
        return out;
    }
    UINT w = 0, h = 0;
    conv->GetSize(&w, &h);
    if (w == 0 || h == 0 || w > 4096 || h > 4096) return out;
    std::vector<uint8_t> px(size_t(w) * h * 4);
    if (SUCCEEDED(conv->CopyPixels(nullptr, w * 4, UINT(px.size()), px.data()))) out.tint = TransferCore::DominantTint(px.data(), int(w), int(h), int(w * 4));
    ComPtr<ID2D1Bitmap> bmp;
    if (SUCCEEDED(g_rt->CreateBitmapFromWicBitmap(conv.Get(), nullptr, &bmp))) {
        out.bitmap = bmp.Get();
        g_keep.push_back(bmp);
    }
    return out;
}

static Loaded LoadImage(const std::wstring& path) {
    ComPtr<IWICBitmapDecoder> dec;
    ComPtr<IWICBitmapFrameDecode> frame;
    if (FAILED(g_wic->CreateDecoderFromFilename(path.c_str(), nullptr, GENERIC_READ, WICDecodeMetadataCacheOnDemand, &dec)) ||
        FAILED(dec->GetFrame(0, &frame))) {
        return {};
    }
    return FromWic(frame.Get());
}

static Loaded LoadAppIcon(const std::wstring& path) {
    ComPtr<IShellItemImageFactory> f;
    if (FAILED(SHCreateItemFromParsingName(path.c_str(), nullptr, IID_PPV_ARGS(&f)))) return {};
    HBITMAP hbm = nullptr;
    if (FAILED(f->GetImage(SIZE{64, 64}, SIIGBF_ICONONLY | SIIGBF_BIGGERSIZEOK, &hbm)) || !hbm) return {};
    ComPtr<IWICBitmap> wb;
    Loaded out;
    if (SUCCEEDED(g_wic->CreateBitmapFromHBITMAP(hbm, nullptr, WICBitmapUsePremultipliedAlpha, &wb))) out = FromWic(wb.Get());
    DeleteObject(hbm);
    return out;
}

static TransferUI::Art Poster(const std::wstring& fileName) {
    const TransferCore::Title t = TransferCore::CleanTitle(fileName);
    TransferUI::Art a;
    a.category = TransferCore::CategoryOf(fileName, t);
    a.seed = TransferCore::NameHash(t.text);
    a.monogram = t.monogram;
    a.episode = t.episode;
    a.extension = TransferCore::ExtensionOf(fileName);
    if (!a.extension.empty() && a.extension[0] == L'.') a.extension.erase(0, 1);
    a.tint = TransferCore::PaletteFor(a.category, a.seed).b;
    return a;
}

static std::wstring Speed(double bps) {
    int unit = 0;
    return TransferCore::FormatSpeed(bps, false, &unit);
}

static std::wstring Percent(float p) { return p < 0 ? L"" : std::to_wstring(int(p * 100 + 0.5f)) + L"%"; }

static TransferUI::Item Make(const std::wstring& fileName, const std::wstring& source, const std::wstring& where, double rate, float progress,
                             double total, double etaSec, int doneByMin) {
    TransferUI::Item it;
    it.title = TransferCore::DisplayTitle(fileName);
    it.source = source;
    it.where = where;
    it.rate = rate;
    it.speed = Speed(rate);
    it.progress = progress;
    it.percent = Percent(progress);
    if (total > 0 && progress >= 0) it.amount = TransferCore::FormatSize(total * progress) + L" of " + TransferCore::FormatSize(total);
    else if (total > 0) it.amount = TransferCore::FormatSize(total);
    it.eta = TransferCore::FormatEta(etaSec);
    if (etaSec > 0) it.doneBy = TransferCore::FormatClock(doneByMin, false);
    it.art = Poster(fileName);
    it.badgeLetter = source.substr(0, 1);
    return it;
}

static void History(TransferUI::View& v, double down, double up, int n) {
    v.history = n;
    for (int i = 0; i < 60; ++i) {
        const double k = 0.75 + 0.25 * std::sin(i * 0.37) + 0.1 * std::sin(i * 1.9);
        v.down[size_t(i)] = float(down * k);
        v.up[size_t(i)] = float(up * (0.6 + 0.4 * std::sin(i * 0.23 + 1)));
    }
}

int wmain(int argc, wchar_t** argv) {
    const wchar_t* out = argc > 1 ? argv[1] : L"transfer_gallery.png";
    CoInitializeEx(nullptr, COINIT_APARTMENTTHREADED);
    const float S = 2.0f;   // rendered at 200% so details can be judged
    const float cardW = 380 * S, cardH = 184 * S, gap = 24 * S, cols = 2;
    const float postersH = 150 * S, pillsH = 70 * S;
    const float width = gap + cols * (cardW + gap), height = gap + 8 * (cardH + gap) + postersH + gap + pillsH + gap;
    ComPtr<ID2D1Factory> factory;
    ComPtr<IDWriteFactory> dw;
    D2D1CreateFactory(D2D1_FACTORY_TYPE_SINGLE_THREADED, factory.GetAddressOf());
    CoCreateInstance(CLSID_WICImagingFactory, nullptr, CLSCTX_INPROC_SERVER, IID_PPV_ARGS(&g_wic));
    DWriteCreateFactory(DWRITE_FACTORY_TYPE_SHARED, __uuidof(IDWriteFactory), reinterpret_cast<IUnknown**>(dw.GetAddressOf()));
    ComPtr<IWICBitmap> bmp;
    g_wic->CreateBitmap(UINT(width), UINT(height), GUID_WICPixelFormat32bppPBGRA, WICBitmapCacheOnLoad, &bmp);
    ComPtr<ID2D1RenderTarget> rt;
    factory->CreateWicBitmapRenderTarget(bmp.Get(), D2D1::RenderTargetProperties(D2D1_RENDER_TARGET_TYPE_DEFAULT,
        D2D1::PixelFormat(DXGI_FORMAT_B8G8R8A8_UNORM, D2D1_ALPHA_MODE_PREMULTIPLIED)), &rt);
    g_rt = rt.Get();
    SkyArt::Painter painter;
    painter.rt = rt.Get();
    painter.factory = factory.Get();
    SkyUI::Ui ui;
    ui.rt = rt.Get();
    ui.factory = factory.Get();
    ui.dw = dw.Get();
    ui.painter = &painter;
    ui.scale = S;

    // Art and icons from this PC, when it has them.
    const std::wstring steam = L"C:\\Program Files (x86)\\Steam_1\\";
    const Loaded bf1 = LoadImage(steam + L"appcache\\librarycache\\1238840\\library_600x900.jpg");
    const Loaded header = LoadImage(steam + L"appcache\\librarycache\\431960\\header.jpg");
    const Loaded iSteam = LoadAppIcon(steam + L"steam.exe");
    const Loaded iChrome = LoadAppIcon(L"C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe");
    const Loaded iFirefox = LoadAppIcon(L"C:\\Program Files\\Mozilla Firefox\\firefox.exe");
    const Loaded iBrave = LoadAppIcon(L"C:\\Program Files\\BraveSoftware\\Brave-Browser\\Application\\brave.exe");
    const Loaded iFdm = LoadAppIcon(L"C:\\Program Files\\Softdeluxe\\Free Download Manager\\fdm.exe");
    const Loaded iQbt = LoadAppIcon(L"C:\\Program Files\\qBittorrent\\qbittorrent.exe");
    const Loaded iExplorer = LoadAppIcon(L"C:\\Windows\\explorer.exe");
    printf("art: bf1 %d header %d icons %d%d%d%d%d%d%d\n", !!bf1.bitmap, !!header.bitmap, !!iSteam.bitmap, !!iChrome.bitmap, !!iFirefox.bitmap,
           !!iBrave.bitmap, !!iFdm.bitmap, !!iQbt.bitmap, !!iExplorer.bitmap);

    // The samples.
    TransferUI::Item game = Make(L"Battlefield 1", L"Steam", L"Updating", 9.08e6, 0.37f, 89.6e9, 6200, 23 * 60 + 11);
    game.title = L"Battlefield™ 1";
    if (bf1.bitmap) {
        game.art.bitmap = bf1.bitmap;
        game.art.tint = bf1.tint ? bf1.tint : game.art.tint;
    }
    game.art.category = Category::Game;
    game.badge = iSteam.bitmap;

    TransferUI::Item torrent = Make(L"Dune.Part.Two.2024.2160p.WEB-DL.DDP5.1.Atmos.H.265-FLUX.mkv", L"qBittorrent", L"Movies", 6.2e6, 0.64f,
                                    21.4e9, 1310, 20 * 60 + 4);
    torrent.upSpeed = Speed(820e3);
    torrent.badge = iQbt.bitmap;

    TransferUI::Item browser = Make(L"blender-4.2.3-windows-x64.msi", L"Brave", L"Downloads", 14.1e6, 0.62f, 352e6, 12, 19 * 60 + 41);
    browser.badge = iBrave.bitmap;

    TransferUI::Item upload = Make(L"Goa trip 2026.zip", L"Chrome", L"Google Drive", 2.4e6, 0.21f, 4.3e9, 1440, 20 * 60 + 7);
    upload.upload = true;
    upload.phase = Phase::Uploading;
    upload.speed = Speed(2.4e6);
    upload.badge = iChrome.bitmap;

    TransferUI::Item stalled = Make(L"007-First-Light-SteamRIP.com.rar", L"Free Download Manager", L"Downloads", 0, 0.043f, 49.3e9, 0, 0);
    stalled.phase = Phase::Stalled;
    stalled.phaseText = L"No data for 40 s · the server stopped answering";
    stalled.badge = iFdm.bitmap;

    TransferUI::Item copy = Make(L"Photos 2019-2025", L"File Explorer", L"to D:\\Backup", 182e6, 0.81f, 61e9, 62, 19 * 60 + 39);
    copy.phase = Phase::Copying;
    copy.art.category = Category::Image;
    copy.badge = iExplorer.bitmap;

    TransferUI::Item firefoxUnknown = Make(L"ubuntu-24.04.1-desktop-amd64.iso", L"Firefox", L"Downloads", 11.3e6, -1.0f, 0, 0, 0);
    firefoxUnknown.amount = L"1.82 GB so far";
    firefoxUnknown.badge = iFirefox.bitmap;

    TransferUI::Item installing = Make(L"Wallpaper Engine", L"Steam", L"Installing", 0, 0.92f, 1.1e9, 95, 19 * 60 + 40);
    installing.phase = Phase::Installing;
    installing.phaseText = L"Unpacking files · about 2 min";
    installing.title = L"Wallpaper Engine";
    installing.art.category = Category::Game;
    if (header.bitmap) {
        installing.art.bitmap = header.bitmap;
        installing.art.tint = header.tint ? header.tint : installing.art.tint;
    }
    installing.badge = iSteam.bitmap;

    TransferUI::Item group = Make(L"Linux ISOs", L"qBittorrent", L"5 torrents", 3.1e6, 0.48f, 18e9, 2900, 20 * 60 + 31);
    group.groupCount = 5;
    group.title = L"5 torrents";
    group.art = Poster(L"archlinux-2026.12.01-x86_64.iso.torrent");
    group.badge = iQbt.bitmap;

    TransferUI::Item queued = Make(L"Hollow Knight Silksong", L"Steam", L"Queued", 0, 0.0f, 7.2e9, 0, 0);
    queued.phase = Phase::Queued;
    queued.phaseText = L"Queued #2";
    queued.art.category = Category::Game;
    queued.badge = iSteam.bitmap;

    TransferUI::Item episode = Make(L"The.Bear.S03E04.1080p.WEB.h264-ETHEL.mkv", L"qBittorrent", L"TV", 4.4e6, 0.88f, 2.1e9, 58, 19 * 60 + 39);
    episode.badge = iQbt.bitmap;

    rt->BeginDraw();
    rt->Clear(D2D1::ColorF(0.16f, 0.17f, 0.20f, 1));
    ComPtr<ID2D1SolidColorBrush> island;
    rt->CreateSolidColorBrush(D2D1::ColorF(0, 0, 0, 1), &island);
    const auto card = [&](int i, const TransferUI::View& v, double t) {
        const float x = gap + (i % 2) * (cardW + gap), y = gap + (i / 2) * (cardH + gap);
        const D2D1_RECT_F r = D2D1::RectF(x, y, x + cardW, y + cardH);
        rt->FillRoundedRectangle(D2D1::RoundedRect(r, 44 * S, 44 * S), island.Get());
        TransferUI::RoundClip clip(ui, r, 44 * S);
        TransferUI::Hits hits;
        TransferUI::DrawTransfers(ui, r, v, t, &hits);
    };

    {   // 0: one game, its Steam cover filling up.
        TransferUI::View v;
        v.items = {game};
        History(v, 9e6, 0.1e6, 60);
        card(0, v, 3.3);
    }
    {   // 1: a torrent, seeding back while it downloads; a generated video poster.
        TransferUI::View v;
        v.items = {torrent};
        History(v, 6e6, 0.8e6, 44);
        card(1, v, 1.2);
    }
    {   // 2: a browser download of an installer.
        TransferUI::View v;
        v.items = {browser};
        v.backgroundText = L"Background · Windows Update ↓ 1.2 MB/s";
        History(v, 14e6, 0, 20);
        card(2, v, 2.0);
    }
    {   // 3: an upload.
        TransferUI::View v;
        v.items = {upload};
        History(v, 0.05e6, 2.4e6, 60);
        card(3, v, 2.6);
    }
    {   // 4: a deck of four.
        TransferUI::View v;
        v.items = {game, torrent, browser, copy};
        v.header = L"4 downloading";
        v.totalDown = Speed(9.08e6 + 6.2e6 + 14.1e6 + 182e6);
        v.totalUp = Speed(820e3);
        History(v, 30e6, 0.8e6, 60);
        card(4, v, 0.8);
    }
    {   // 5: more than fit: "+N".
        TransferUI::View v;
        v.items = {torrent, group, upload, firefoxUnknown, queued, episode};
        v.header = L"5 downloading · 1 uploading";
        v.totalDown = Speed(6.2e6 + 3.1e6 + 11.3e6 + 4.4e6);
        v.totalUp = Speed(2.4e6 + 820e3);
        History(v, 25e6, 3.2e6, 60);
        card(5, v, 1.7);
    }
    {   // 6: stalled, on a metered connection.
        TransferUI::View v;
        v.items = {stalled};
        v.meteredText = L"Metered connection · 43.9 GB still to come";
        History(v, 0.0, 0.0, 60);
        for (int i = 0; i < 20; ++i) v.down[size_t(i)] = 5e6f;
        card(6, v, 1.0);
    }
    {   // 7: Steam installing, with a landscape header as the art.
        TransferUI::View v;
        v.items = {installing};
        History(v, 0.0, 0.0, 10);
        card(7, v, 1.0);
    }
    {   // 8: the list page.
        TransferUI::View v;
        v.items = {torrent, group, upload, firefoxUnknown, queued, episode};
        v.listPage = true;
        v.header = L"6 transfers";
        v.totalDown = Speed(25e6);
        v.totalUp = Speed(3.2e6);
        card(8, v, 1.0);
    }
    {   // 9: all quiet.
        TransferUI::View v;
        v.quietTitle = L"All quiet";
        v.quietSub = L"Nothing downloading or uploading";
        v.todayLine = L"Today  ↓ 12.4 GB   ↑ 860 MB";
        const float month[30] = {0, 0, 0, 0, 0, 0, 0, 0, 1200, 300, 80, 4600, 900, 150, 0, 2200, 640, 9800, 420, 75, 1300, 260, 3100, 12, 880, 5400, 230, 690, 1500, 13200};
        for (int i = 0; i < 30; ++i) v.days[size_t(i)] = month[i];
        v.dayCount = 22;
        v.monthText = L"22 days  ↓ 41.2 GB  ↑ 3.1 GB";
        v.topApps = {{iSteam.bitmap, L"S", L"8.1 GB", 0x2A475E}, {iQbt.bitmap, L"q", L"3.2 GB", 0x3A6EA5}, {iChrome.bitmap, L"C", L"914 MB", 0x4285F4},
                     {iFdm.bitmap, L"F", L"212 MB", 0x2FA84F}};
        for (auto& a : v.topApps) a.canOpen = true;
        v.topApps[1].label = L"qBittorrent · 3.2 GB today · click to open";   // the mouse on it
        v.hoverAct = TransferUI::Act::TopApp;
        v.hoverItem = 1;
        v.hoverLabel = v.topApps[1].label;
        v.recent = {L"Battlefield 1 · ready to play · 7:02 PM", L"blender-4.2.3-windows-x64.msi · 352 MB · 6:48 PM"};
        card(9, v, 1.0);
    }

    {   // 10: the Done card, the mouse on Open.
        TransferUI::View v;
        TransferUI::Item d = browser;
        d.phase = Phase::Done;
        d.phaseText = L"Downloaded";
        d.progress = 1.0f;
        d.amount = L"352 MB";
        d.eta = L"Finished at 7:12 PM";
        d.where = L"Downloads";
        d.speed.clear();
        d.rate = 0;
        d.hasFile = d.canPhone = d.canOpenApp = true;
        d.coverLabel = L"Open";
        v.showDone = true;
        v.done = d;
        v.hoverAct = TransferUI::Act::OpenFile;
        v.hoverItem = -1;
        v.hoverLabel = L"Open";
        card(10, v, 1.0);
    }
    {   // 11: a download, the mouse on its app badge.
        TransferUI::View v;
        TransferUI::Item fdm = Make(L"GIMP-3.0.2-setup.exe", L"Free Download Manager", L"Downloads", 7.4e6, 0.58f, 318e6, 19, 19 * 60 + 41);
        fdm.badge = iFdm.bitmap;
        fdm.canPause = fdm.canOpenApp = fdm.hasFile = true;
        fdm.coverLabel = L"Show in folder";
        v.items = {fdm};
        v.hoverAct = TransferUI::Act::OpenApp;
        v.hoverItem = 0;
        v.hoverLabel = L"Open Free Download Manager";
        History(v, 7e6, 0.05e6, 40);
        card(11, v, 1.4);
    }
    const auto past = [&](int i, const std::wstring& name, const std::wstring& source, ID2D1Bitmap* badge, const std::wstring& sub,
                          const std::wstring& when) {
        TransferUI::Past p;
        p.index = TransferUI::kPastBase + i;
        p.title = TransferCore::DisplayTitle(name);
        p.source = source;
        p.badge = badge;
        p.badgeLetter = source.substr(0, 1);
        p.sub = sub;
        p.when = when;
        p.art = Poster(name);
        p.hasFolder = p.canOpenFile = p.canOpenApp = true;
        p.rowLabel = L"Show in folder";
        return p;
    };
    {   // 12: all quiet, with the last two finished downloads and the way to the rest.
        TransferUI::View v;
        v.quietTitle = L"All quiet";
        v.quietSub = L"Nothing downloading or uploading";
        v.todayLine = L"Today  ↓ 12.4 GB   ↑ 860 MB";
        v.topApps = {{iSteam.bitmap, L"S", L"8.1 GB", 0x2A475E}, {iQbt.bitmap, L"q", L"3.2 GB", 0x3A6EA5}, {iChrome.bitmap, L"C", L"914 MB", 0x4285F4}};
        v.historyTotal = 7;
        TransferUI::Past bf = past(0, L"Battlefield 1", L"Steam", iSteam.bitmap, L"ready to play", L"7:02 PM");
        bf.title = L"Battlefield™ 1";
        bf.game = true;
        bf.hasFolder = bf.canOpenFile = false;
        bf.rowLabel = L"Open it in Steam";
        if (bf1.bitmap) bf.art.bitmap = bf1.bitmap;
        bf.art.category = Category::Game;
        v.pasts = {bf, past(1, L"blender-4.2.3-windows-x64.msi", L"Brave", iBrave.bitmap, L"352 MB", L"6:48 PM")};
        v.hoverAct = TransferUI::Act::History;
        v.hoverItem = TransferUI::kPastBase + 1;
        v.hoverLabel = L"Show in folder";
        card(12, v, 1.0);
    }
    {   // 13: the history page: a moved file, the mouse on a row, Clear asked once.
        TransferUI::View v;
        v.historyPage = true;
        v.historyTotal = 7;
        v.historyFirst = 0;
        v.clearArmed = true;
        TransferUI::Past gone = past(2, L"Dune.Part.Two.2024.2160p.WEB-DL.mkv", L"qBittorrent", iQbt.bitmap, L"Moved or deleted", L"Yesterday 9:14 PM");
        gone.missing = true;
        gone.hasFolder = gone.canOpenFile = false;
        v.pasts = {past(0, L"GIMP-3.0.2-setup.exe", L"Free Download Manager", iFdm.bitmap, L"Free Download Manager · 318 MB", L"7:20 PM"),
                   past(1, L"blender-4.2.3-windows-x64.msi", L"Brave", iBrave.bitmap, L"Brave · 352 MB", L"6:48 PM"), gone,
                   past(3, L"Annual Report - Final.pdf", L"Chrome", iChrome.bitmap, L"Chrome · 2.4 MB", L"28 Nov")};
        v.hoverAct = TransferUI::Act::History;
        v.hoverItem = TransferUI::kPastBase + 1;
        v.hoverLabel = L"Show in folder";
        card(13, v, 1.0);
    }

    {   // 14: paused from the island (its speed held to a trickle): the app still runs.
        TransferUI::View v;
        TransferUI::Item p = torrent;
        p.phase = Phase::Paused;
        p.phaseText = L"Paused from the island";
        p.rate = 0;
        p.speed.clear();
        p.upSpeed.clear();
        p.eta.clear();
        p.doneBy.clear();
        p.canPause = p.paused = p.canOpenApp = p.hasFile = true;
        v.items = {p};
        v.hoverAct = TransferUI::Act::Pause;
        v.hoverItem = 0;
        v.hoverLabel = L"Resume";
        History(v, 6e6, 0.8e6, 60);
        for (int i = 50; i < 60; ++i) v.down[size_t(i)] = v.up[size_t(i)] = 0;
        card(14, v, 1.0);
    }
    {   // 15: paused by freezing (it was already downloading when the island first saw its app).
        TransferUI::View v;
        TransferUI::Item p = stalled;
        p.phase = Phase::Paused;
        p.phaseText = L"App frozen until you resume";
        p.canPause = p.paused = p.canOpenApp = p.hasFile = true;
        v.items = {p};
        History(v, 0.0, 0.0, 60);
        card(15, v, 1.0);
    }

    // Posters: one per category, at cover size.
    {
        const wchar_t* names[] = {L"notes", L"Interstellar.2014.1080p.BluRay.x264.mkv", L"Daft Punk - Discovery.flac", L"project-backup.7z",
                                  L"Win11_24H2_English_x64.iso", L"python-3.13.1-amd64.exe", L"Annual Report - Final.pdf", L"IMG_2041.HEIC",
                                  L"node-v22.12.0.tar.gz", L"Hades II [FitGirl Repack]", L"archlinux.torrent"};
        const float y = gap + 8 * (cardH + gap), pw = 82 * S, ph = 123 * S, step = (width - gap * 2 - pw) / 10.0f;
        for (int i = 0; i < 11; ++i) {
            const D2D1_RECT_F r = D2D1::RectF(gap + step * i, y, gap + step * i + pw, y + ph);
            TransferUI::Art a = Poster(names[i]);
            if (i == 9) a.category = Category::Game;
            if (i == 10) a.category = Category::Torrent;
            TransferUI::RoundClip clip(ui, r, 10 * S);
            TransferUI::DrawArt(ui, r, a);
        }
    }
    // The collapsed island: one ring with its text; three rings; an unknown-size glint; metered.
    {
        const float y = gap + 8 * (cardH + gap) + postersH + gap;
        const float ph = 36 * S, mid = y + ph * 0.5f;
        float x = gap;
        const auto pill = [&](float w) {
            rt->FillRoundedRectangle(D2D1::RoundedRect(D2D1::RectF(x, y, x + w, y + ph), ph * 0.5f, ph * 0.5f), island.Get());
        };
        // One transfer.
        pill(222 * S);
        SkyUI::Text(ui, L"7:05 PM", 14, DWRITE_FONT_WEIGHT_SEMI_BOLD, D2D1::RectF(x + 16 * S, y, x + 90 * S, y + ph), SkyUI::White(0.96f));
        TransferUI::DrawOrbitRings(ui, D2D1::Point2F(x + 110 * S, mid), 12 * S, {{0.37f, game.art.tint}}, &game.art, 1.0, false, false);
        SkyUI::Text(ui, L"37% · 1 h 44 min", 12, DWRITE_FONT_WEIGHT_SEMI_BOLD, D2D1::RectF(x + 128 * S, y, x + 218 * S, y + ph), SkyUI::White(0.92f));
        x += 222 * S + gap;
        // Three.
        pill(216 * S);
        SkyUI::Text(ui, L"7:05 PM", 14, DWRITE_FONT_WEIGHT_SEMI_BOLD, D2D1::RectF(x + 16 * S, y, x + 90 * S, y + ph), SkyUI::White(0.96f));
        TransferUI::DrawOrbitRings(ui, D2D1::Point2F(x + 110 * S, mid), 13 * S,
                                   {{0.37f, game.art.tint}, {0.64f, torrent.art.tint}, {-1.0f, TransferUI::kUpTint, true, false, 2.4e6}}, &game.art, 1.0,
                                   false, false);
        SkyUI::Text(ui, L"↓ 15.3 MB/s · 3", 12, DWRITE_FONT_WEIGHT_SEMI_BOLD, D2D1::RectF(x + 129 * S, y, x + 212 * S, y + ph), SkyUI::White(0.92f));
        x += 216 * S + gap;
        // Unknown size, a poster thumbnail.
        pill(120 * S);
        TransferUI::DrawOrbitRings(ui, D2D1::Point2F(x + 24 * S, mid), 12 * S, {{-1.0f, firefoxUnknown.art.tint, false, false, 11e6}},
                                   &firefoxUnknown.art, 0.7, false, false);
        SkyUI::Text(ui, L"11.3 MB/s", 12, DWRITE_FONT_WEIGHT_SEMI_BOLD, D2D1::RectF(x + 44 * S, y, x + 116 * S, y + ph), SkyUI::White(0.92f));
        x += 120 * S + gap;
        // Stalled on a metered connection.
        pill(110 * S);
        TransferUI::DrawOrbitRings(ui, D2D1::Point2F(x + 24 * S, mid), 12 * S, {{0.043f, stalled.art.tint, false, true}}, &stalled.art, 0.0, false, true);
        SkyUI::Text(ui, L"Stalled", 12, DWRITE_FONT_WEIGHT_SEMI_BOLD, D2D1::RectF(x + 44 * S, y, x + 106 * S, y + ph), D2D1::ColorF(1.0f, 0.8f, 0.45f, 1.0f));
    }
    const HRESULT drawn = rt->EndDraw();

    ComPtr<IWICStream> stream;
    ComPtr<IWICBitmapEncoder> enc;
    ComPtr<IWICBitmapFrameEncode> frame;
    WICPixelFormatGUID fmt = GUID_WICPixelFormat32bppBGRA;
    g_wic->CreateStream(&stream);
    stream->InitializeFromFilename(out, GENERIC_WRITE);
    g_wic->CreateEncoder(GUID_ContainerFormatPng, nullptr, &enc);
    enc->Initialize(stream.Get(), WICBitmapEncoderNoCache);
    enc->CreateNewFrame(&frame, nullptr);
    frame->Initialize(nullptr);
    frame->SetSize(UINT(width), UINT(height));
    frame->SetPixelFormat(&fmt);
    frame->WriteSource(bmp.Get(), nullptr);
    frame->Commit();
    const HRESULT saved = enc->Commit();
    printf("draw 0x%08lx save 0x%08lx\n", (unsigned long)drawn, (unsigned long)saved);
    return SUCCEEDED(drawn) && SUCCEEDED(saved) ? 0 : 1;
}
