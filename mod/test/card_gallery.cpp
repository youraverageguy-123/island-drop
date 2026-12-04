// Renders the weather and air quality cards (the mod's SkyUI code) on island-shaped black backgrounds, with sample
// views: day and night, the Sky page, good and bad air, and the collapsed island. run.mjs builds it:
//   build\card_gallery.exe <out.png>
#define WIN32_LEAN_AND_MEAN
#define NOMINMAX
#include <windows.h>
#include <d2d1.h>
#include <dwrite.h>
#include <wincodec.h>
#include <wrl/client.h>

#include <algorithm>
#include <array>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <string>
#include <vector>

#include "build/sky_core.inc"
#include "build/sky_art.inc"
#include "build/sky_ui.inc"

using Microsoft::WRL::ComPtr;
using SkyCore::DayPhase;
using SkyCore::Scene;

static SkyArt::Input Sky(Scene s, int k, DayPhase p, double lit = 0.42, bool waxing = false, Scene nearby = Scene::Clear, unsigned flags = 0) {
    SkyArt::Input in;
    in.sky.scene = s;
    in.sky.intensity = k;
    in.sky.nearby = nearby;
    in.sky.flags = flags;
    in.phase = p;
    in.moon.lit = lit;
    in.moon.waxing = waxing;
    in.moon.phase = SkyCore::PhaseIndex(waxing ? std::acos(1 - 2 * lit) / 6.2832 : 1 - std::acos(1 - 2 * lit) / 6.2832);
    in.moonUp = true;
    return in;
}

static SkyUI::WeatherView Evening() {
    SkyUI::WeatherView v;
    v.hasData = true;
    v.city = L"Bangalore";
    v.temp = L"23°";
    v.headline = L"Rain nearby";
    v.highLow = L"H 27°  L 18°  ·  Feels 23°";
    v.notes = L"Wind 14 km/h ←  ·  Humidity 77%";
    v.pageLink = L"Sky ›";
    v.sky = Sky(Scene::Cloudy, 1, DayPhase::Night, 0.42, false, Scene::Rain);
    const wchar_t* times[] = {L"9 PM", L"12 AM", L"3 AM", L"6 AM", L"9 AM", L"12 PM"};
    const wchar_t* temps[] = {L"21°", L"20°", L"19°", L"18°", L"22°", L"26°"};
    const wchar_t* pops[] = {L"23%", L"", L"", L"", L"", L"40%"};
    const SkyArt::Input skies[] = {Sky(Scene::Cloudy, 1, DayPhase::Night, 0.42, false, Scene::Rain), Sky(Scene::Clear, 1, DayPhase::Night),
                                   Sky(Scene::PartlyCloudy, 1, DayPhase::Night), Sky(Scene::Clear, 1, DayPhase::Sunrise),
                                   Sky(Scene::PartlyCloudy, 1, DayPhase::Day), Sky(Scene::Rain, 1, DayPhase::Day)};
    for (int i = 0; i < 6; ++i) v.hours.push_back({times[i], temps[i], pops[i], skies[i]});
    return v;
}

static SkyUI::WeatherView Storm() {
    SkyUI::WeatherView v = Evening();
    v.temp = L"26°";
    v.headline = L"Thunderstorm";
    v.highLow = L"H 29°  L 21°  ·  Feels 29°";
    v.notes = L"Gusts 48 km/h  ·  Rain 90%";
    v.sky = Sky(Scene::Thunderstorm, 3, DayPhase::Day, 0.4, false, Scene::Clear, SkyCore::kWindy);
    v.hours[0].sky = Sky(Scene::Thunderstorm, 3, DayPhase::Day);
    v.hours[0].chance = L"90%";
    return v;
}

static SkyUI::WeatherView SkyPage(bool night) {
    SkyUI::WeatherView v = Evening();
    v.skyPage = true;
    v.pageLink = L"‹ Now";
    v.arcTitle = night ? L"Moon · Bangalore" : L"Sun · Bangalore";
    v.arcIsMoon = night;
    v.arcFraction = night ? -1.0f : 0.62f;
    v.riseText = night ? L"↑ 12:41 AM" : L"↑ 6:26 AM";
    v.setText = night ? L"1:06 PM ↓" : L"5:52 PM ↓";
    v.arcCaption = night ? L"Moonrise in 5 h 36 min" : L"Sunset in 4 h 20 min";
    v.moon.lit = 0.42;
    v.moon.waxing = false;
    v.moon.phase = 7;
    v.moonName = L"Waning crescent";
    v.moonLit = L"42% lit";
    v.moonNext = night ? L"rises 12:41 AM" : L"sets 1:06 PM";
    v.stats = {{L"UV", night ? L"Peak 9" : L"7 high"}, {L"Visibility", L"10 km"}, {L"Pressure", L"1016 hPa"}, {L"Daylight", L"11 h 26 min"}};
    if (!night) v.sky = Sky(Scene::PartlyCloudy, 1, DayPhase::Day);
    return v;
}

static SkyUI::AqiView Air(int value, int cat, float pm25) {
    SkyUI::AqiView v;
    v.valid = true;
    v.title = L"Air quality · Bangalore";
    v.source = L"India AQI · 2 min ago";
    v.value = std::to_wstring(value);
    v.category = cat == 1 ? L"Satisfactory" : L"Very poor";
    v.color = SkyCore::CpcbColor(cat);
    v.lead = cat == 1 ? L"Mostly ozone (O₃)" : L"Mostly PM2.5";
    v.advice = SkyCore::CpcbAdvice(cat)[0] == 'M' && cat == 1 ? L"Minor breathing discomfort for sensitive people"
                                                              : L"Respiratory illness on long exposure";
    for (int i = 0; i < 6; ++i) v.bandColors[size_t(i)] = SkyCore::CpcbColor(i);
    v.marker = float(value) / 500.0f;
    const struct { const wchar_t* n; double c; SkyCore::Pollutant p; } rows[] = {
        {L"PM2.5", pm25, SkyCore::Pollutant::Pm25}, {L"PM10", pm25 * 1.3, SkyCore::Pollutant::Pm10}, {L"NO₂", 10, SkyCore::Pollutant::No2},
        {L"SO₂", 6, SkyCore::Pollutant::So2}, {L"O₃", 98, SkyCore::Pollutant::O3}, {L"CO", 0.6, SkyCore::Pollutant::Co}};
    for (const auto& r : rows) {
        const double sub = SkyCore::CpcbSubIndex(r.p, r.c);
        wchar_t val[16];
        swprintf_s(val, r.p == SkyCore::Pollutant::Co ? L"%.1f" : L"%.0f", r.c);
        v.rows.push_back({r.n, val, float(sub / 300.0), SkyCore::CpcbColor(SkyCore::CpcbCategory(sub))});
    }
    v.sparkLabel = L"PM2.5 · last 24 h";
    for (int i = 0; i < 24; ++i) {
        v.spark[size_t(i)] = float(pm25 * (0.7 + 0.5 * std::sin(i / 3.5)));
        v.sparkColors[size_t(i)] = SkyCore::CpcbColor(SkyCore::CpcbCategory(SkyCore::CpcbSubIndex(SkyCore::Pollutant::Pm25, v.spark[size_t(i)])));
    }
    return v;
}

int wmain(int argc, wchar_t** argv) {
    const wchar_t* out = argc > 1 ? argv[1] : L"card_gallery.png";
    CoInitializeEx(nullptr, COINIT_MULTITHREADED);
    const float cardW = 380, cardH = 184, gap = 24, cols = 2;
    const float width = gap + cols * (cardW + gap), height = gap + 5 * (cardH + gap) + 60;
    ComPtr<ID2D1Factory> factory;
    ComPtr<IWICImagingFactory> wic;
    ComPtr<IDWriteFactory> dw;
    D2D1CreateFactory(D2D1_FACTORY_TYPE_SINGLE_THREADED, factory.GetAddressOf());
    CoCreateInstance(CLSID_WICImagingFactory, nullptr, CLSCTX_INPROC_SERVER, IID_PPV_ARGS(&wic));
    DWriteCreateFactory(DWRITE_FACTORY_TYPE_SHARED, __uuidof(IDWriteFactory), reinterpret_cast<IUnknown**>(dw.GetAddressOf()));
    ComPtr<IWICBitmap> bmp;
    wic->CreateBitmap(UINT(width), UINT(height), GUID_WICPixelFormat32bppPBGRA, WICBitmapCacheOnLoad, &bmp);
    ComPtr<ID2D1RenderTarget> rt;
    factory->CreateWicBitmapRenderTarget(bmp.Get(), D2D1::RenderTargetProperties(D2D1_RENDER_TARGET_TYPE_DEFAULT,
        D2D1::PixelFormat(DXGI_FORMAT_B8G8R8A8_UNORM, D2D1_ALPHA_MODE_PREMULTIPLIED)), &rt);
    SkyArt::Painter painter;
    painter.rt = rt.Get();
    painter.factory = factory.Get();
    SkyUI::Ui ui;
    ui.rt = rt.Get();
    ui.factory = factory.Get();
    ui.dw = dw.Get();
    ui.painter = &painter;
    ComPtr<ID2D1SolidColorBrush> island, backdrop;
    rt->CreateSolidColorBrush(D2D1::ColorF(0, 0, 0, 1), &island);
    rt->CreateSolidColorBrush(D2D1::ColorF(0.16f, 0.17f, 0.20f, 1), &backdrop);

    rt->BeginDraw();
    rt->Clear(D2D1::ColorF(0.16f, 0.17f, 0.20f, 1));   // a desktop-ish grey behind, so the island's edge shows
    std::vector<ComPtr<ID2D1RoundedRectangleGeometry>> masks;
    ComPtr<ID2D1Layer> layer;
    rt->CreateLayer(&layer);
    const auto card = [&](int i) {
        const float x = gap + (i % 2) * (cardW + gap), y = gap + (i / 2) * (cardH + gap);
        const D2D1_RECT_F r = D2D1::RectF(x, y, x + cardW, y + cardH);
        rt->FillRoundedRectangle(D2D1::RoundedRect(r, 44, 44), island.Get());
        ComPtr<ID2D1RoundedRectangleGeometry> m;
        factory->CreateRoundedRectangleGeometry(D2D1::RoundedRect(r, 44, 44), &m);
        rt->PushLayer(D2D1::LayerParameters(r, m.Get()), layer.Get());   // the island's own mask
        masks.push_back(m);
        return r;
    };
    SkyUI::Hits hits;
    SkyUI::DrawWeather(ui, card(0), Evening(), 1.7, &hits);
    rt->PopLayer();
    SkyUI::DrawWeather(ui, card(1), Storm(), 13.42, nullptr);
    rt->PopLayer();
    SkyUI::DrawWeather(ui, card(2), SkyPage(false), 1.7, nullptr);
    rt->PopLayer();
    SkyUI::DrawWeather(ui, card(3), SkyPage(true), 1.7, nullptr);
    rt->PopLayer();
    SkyUI::DrawAirQuality(ui, card(4), Air(98, 1, 12), 1.7);
    rt->PopLayer();
    SkyUI::DrawAirQuality(ui, card(5), Air(342, 4, 190), 1.7);
    rt->PopLayer();
    {   // A clear night and a sunny day too.
        SkyUI::WeatherView night = Evening();
        night.headline = L"Clear night";
        night.sky = Sky(Scene::Clear, 1, DayPhase::Night, 0.42, false);
        SkyUI::DrawWeather(ui, card(6), night, 1.7, nullptr);
        rt->PopLayer();
        SkyUI::WeatherView day = Evening();
        day.headline = L"Sunny";
        day.temp = L"27\u00B0";
        day.sky = Sky(Scene::Clear, 1, DayPhase::Day);
        SkyUI::DrawWeather(ui, card(7), day, 1.7, nullptr);
        rt->PopLayer();
    }
    // Collapsed island: clock | live icon, temperature, AQI number in its colour.
    {
        const float x = gap, y = gap + 4 * (cardH + gap);
        const D2D1_RECT_F pill = D2D1::RectF(x, y, x + 210, y + 36);
        rt->FillRoundedRectangle(D2D1::RoundedRect(pill, 18, 18), island.Get());
        SkyUI::Text(ui, L"7:05 PM", 14, DWRITE_FONT_WEIGHT_SEMI_BOLD, D2D1::RectF(x + 16, y, x + 90, y + 36), SkyUI::White(0.96f));
        SkyArt::DrawScene(painter, D2D1::RectF(x + 100, y + 8, x + 120, y + 28), Sky(Scene::Cloudy, 1, DayPhase::Night, 0.42, false, Scene::Rain), 1.7, SkyArt::Detail::Mini);
        SkyUI::Text(ui, L"23°", 14, DWRITE_FONT_WEIGHT_SEMI_BOLD, D2D1::RectF(x + 124, y, x + 160, y + 36), SkyUI::White(0.96f));
        SkyUI::Text(ui, L"98", 12, DWRITE_FONT_WEIGHT_BOLD, D2D1::RectF(x + 160, y, x + 194, y + 36), SkyUI::Rgb(SkyCore::CpcbColor(1)));
    }
    const HRESULT drawn = rt->EndDraw();
    ComPtr<IWICStream> stream;
    ComPtr<IWICBitmapEncoder> enc;
    ComPtr<IWICBitmapFrameEncode> frame;
    WICPixelFormatGUID fmt = GUID_WICPixelFormat32bppBGRA;
    wic->CreateStream(&stream);
    stream->InitializeFromFilename(out, GENERIC_WRITE);
    wic->CreateEncoder(GUID_ContainerFormatPng, nullptr, &enc);
    enc->Initialize(stream.Get(), WICBitmapEncoderNoCache);
    enc->CreateNewFrame(&frame, nullptr);
    frame->Initialize(nullptr);
    frame->SetSize(UINT(width), UINT(height));
    frame->SetPixelFormat(&fmt);
    frame->WriteSource(bmp.Get(), nullptr);
    frame->Commit();
    const HRESULT saved = enc->Commit();
    printf("draw 0x%08lx save 0x%08lx page hit %.0f,%.0f-%.0f,%.0f\n", (unsigned long)drawn, (unsigned long)saved, hits.page.left, hits.page.top,
           hits.page.right, hits.page.bottom);
    return SUCCEEDED(drawn) && SUCCEEDED(saved) ? 0 : 1;
}
