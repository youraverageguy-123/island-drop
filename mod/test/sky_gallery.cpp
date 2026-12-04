// Renders every weather scene the island can show into one PNG contact sheet, with the mod's own SkyArt code:
// each condition by day, golden hour, sunrise, dawn and night, the 8 moon phases, wind, dew and frost, a
// lightning strike, the collapsed-pill size, and three animation frames. run.mjs builds it from the extracted
// SkyCore and SkyArt blocks:  build\sky_gallery.exe <out.png>
#define WIN32_LEAN_AND_MEAN
#define NOMINMAX
#include <windows.h>
#include <d2d1.h>
#include <dwrite.h>
#include <wincodec.h>
#include <wrl/client.h>

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <string>
#include <vector>

#include "build/sky_core.inc"
#include "build/sky_art.inc"

using Microsoft::WRL::ComPtr;
using SkyCore::DayPhase;
using SkyCore::Scene;

struct Cell {
    const wchar_t* label;
    Scene scene;
    int intensity;
    unsigned flags;
    DayPhase phase;
    double moonLit;
    bool waxing;
    bool moonUp;
    double t;
};

static SkyArt::Input MakeInput(const Cell& c) {
    SkyArt::Input in;
    in.sky.scene = c.scene;
    in.sky.intensity = c.intensity;
    in.sky.flags = c.flags;
    in.phase = c.phase;
    in.moon.lit = c.moonLit;
    in.moon.waxing = c.waxing;
    in.moonUp = c.moonUp;
    return in;
}

int wmain(int argc, wchar_t** argv) {
    const wchar_t* out = argc > 1 ? argv[1] : L"sky_gallery.png";
    CoInitializeEx(nullptr, COINIT_MULTITHREADED);

    // A moment with a lightning strike in it, for the storm cell.
    double strike = 0;
    for (double t = 0; t < 60; t += 0.01) {
        if (SkyArt::LightningFlash(t, 7) >= 0.99f) { strike = t + 0.03; break; }
    }
    const double T = 1.7;
    using P = DayPhase;
    const std::vector<std::vector<Cell>> rows = {
        {{L"Sunny", Scene::Clear, 1, 0, P::Day, 0.7, false, true, T},
         {L"Golden hour", Scene::Clear, 1, 0, P::Golden, 0.7, false, true, T},
         {L"Sunrise", Scene::Clear, 1, 0, P::Sunrise, 0.7, false, true, T},
         {L"Dawn", Scene::Clear, 1, 0, P::Dawn, 0.7, false, true, T},
         {L"Dusk", Scene::Clear, 1, 0, P::Dusk, 0.7, false, true, T},
         {L"Clear night (64%)", Scene::Clear, 1, 0, P::Night, 0.64, false, true, T},
         {L"Clear night (crescent)", Scene::Clear, 1, 0, P::Night, 0.18, true, true, T},
         {L"Clear night, moon down", Scene::Clear, 1, 0, P::Night, 0.64, false, false, T}},
        {{L"Partly cloudy", Scene::PartlyCloudy, 1, 0, P::Day, 0.7, false, true, T},
         {L"Partly cloudy, golden", Scene::PartlyCloudy, 1, 0, P::Golden, 0.7, false, true, T},
         {L"Partly cloudy, sunset", Scene::PartlyCloudy, 1, 0, P::Sunset, 0.7, false, true, T},
         {L"Partly cloudy night", Scene::PartlyCloudy, 1, 0, P::Night, 0.9, true, true, T},
         {L"Cloudy", Scene::Cloudy, 1, 0, P::Day, 0.7, false, true, T},
         {L"Cloudy night", Scene::Cloudy, 1, 0, P::Night, 0.7, false, true, T},
         {L"Overcast", Scene::Overcast, 1, 0, P::Day, 0.7, false, true, T},
         {L"Overcast night", Scene::Overcast, 1, 0, P::Night, 0.7, false, true, T}},
        {{L"Fog", Scene::Fog, 2, 0, P::Day, 0.7, false, true, T},
         {L"Fog, night", Scene::Fog, 2, 0, P::Night, 0.7, false, true, T},
         {L"Mist", Scene::Mist, 1, 0, P::Dawn, 0.7, false, true, T},
         {L"Hazy", Scene::Haze, 1, 0, P::Day, 0.7, false, true, T},
         {L"Smog", Scene::Haze, 3, SkyCore::kSmog, P::Day, 0.7, false, true, T},
         {L"Smog, night", Scene::Haze, 2, SkyCore::kSmog, P::Night, 0.7, false, true, T},
         {L"Drizzle", Scene::Drizzle, 1, 0, P::Day, 0.7, false, true, T},
         {L"Drizzle, night", Scene::Drizzle, 1, 0, P::Night, 0.7, false, true, T}},
        {{L"Light rain", Scene::Rain, 1, 0, P::Day, 0.7, false, true, T},
         {L"Rain", Scene::Rain, 2, 0, P::Day, 0.7, false, true, T},
         {L"Heavy rain", Scene::Rain, 3, 0, P::Day, 0.7, false, true, T},
         {L"Heavy rain, night", Scene::Rain, 3, 0, P::Night, 0.7, false, true, T},
         {L"Showers", Scene::Showers, 2, 0, P::Day, 0.7, false, true, T},
         {L"Showers, night", Scene::Showers, 2, 0, P::Night, 0.5, true, true, T},
         {L"Thunderstorm (strike)", Scene::Thunderstorm, 3, 0, P::Day, 0.7, false, true, strike},
         {L"Thunder nearby", Scene::ThunderNearby, 1, 0, P::Night, 0.7, false, true, strike}},
        {{L"Light snow", Scene::Snow, 1, 0, P::Day, 0.7, false, true, T},
         {L"Heavy snow", Scene::Snow, 3, 0, P::Day, 0.7, false, true, T},
         {L"Sleet", Scene::Sleet, 2, 0, P::Day, 0.7, false, true, T},
         {L"Windy, sunny", Scene::Clear, 1, SkyCore::kWindy, P::Day, 0.7, false, true, T},
         {L"Gale, overcast", Scene::Overcast, 1, SkyCore::kWindy | SkyCore::kGale, P::Day, 0.7, false, true, T},
         {L"Windy rain", Scene::Rain, 2, SkyCore::kWindy, P::Day, 0.7, false, true, T},
         {L"Dew (clear night)", Scene::Clear, 1, SkyCore::kDew, P::Night, 0.4, true, true, T},
         {L"Frost (dawn)", Scene::Clear, 1, SkyCore::kFrost, P::Dawn, 0.4, true, true, T}},
        {{L"New moon", Scene::Clear, 1, 0, P::Night, 0.0, true, true, T},
         {L"Waxing crescent", Scene::Clear, 1, 0, P::Night, 0.20, true, true, T},
         {L"First quarter", Scene::Clear, 1, 0, P::Night, 0.50, true, true, T},
         {L"Waxing gibbous", Scene::Clear, 1, 0, P::Night, 0.80, true, true, T},
         {L"Full moon", Scene::Clear, 1, 0, P::Night, 1.0, true, true, T},
         {L"Waning gibbous", Scene::Clear, 1, 0, P::Night, 0.80, false, true, T},
         {L"Last quarter", Scene::Clear, 1, 0, P::Night, 0.50, false, true, T},
         {L"Waning crescent", Scene::Clear, 1, 0, P::Night, 0.20, false, true, T}},
    };
    const int cols = 8;
    const float cw = 170, ch = 150, pad = 10;
    const int miniRows = 2, frameRows = 1;
    const float width = pad + cols * (cw + pad);
    const float height = pad + float(rows.size()) * (ch + pad) + miniRows * 70 + frameRows * (ch + pad) + 60;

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
    ComPtr<IDWriteTextFormat> label, title;
    dw->CreateTextFormat(L"Segoe UI", nullptr, DWRITE_FONT_WEIGHT_SEMI_BOLD, DWRITE_FONT_STYLE_NORMAL, DWRITE_FONT_STRETCH_NORMAL, 12.0f, L"en-us", &label);
    dw->CreateTextFormat(L"Segoe UI", nullptr, DWRITE_FONT_WEIGHT_BOLD, DWRITE_FONT_STYLE_NORMAL, DWRITE_FONT_STRETCH_NORMAL, 16.0f, L"en-us", &title);
    label->SetTextAlignment(DWRITE_TEXT_ALIGNMENT_CENTER);

    SkyArt::Painter p;
    p.rt = rt.Get();
    p.factory = factory.Get();
    ComPtr<ID2D1SolidColorBrush> text, card;
    rt->CreateSolidColorBrush(D2D1::ColorF(0.85f, 0.86f, 0.9f, 1), &text);
    rt->CreateSolidColorBrush(D2D1::ColorF(0.07f, 0.07f, 0.09f, 1), &card);

    rt->BeginDraw();
    rt->Clear(D2D1::ColorF(0, 0, 0, 1));
    float y = pad;
    for (const auto& row : rows) {
        float x = pad;
        for (const Cell& c : row) {
            const D2D1_RECT_F cell = D2D1::RectF(x, y, x + cw, y + ch);
            rt->FillRoundedRectangle(D2D1::RoundedRect(cell, 18, 18), card.Get());
            const SkyArt::Input in = MakeInput(c);
            SkyArt::DrawTint(p, cell, 18, in, 1.0f);
            SkyArt::DrawScene(p, D2D1::RectF(x + 30, y + 8, x + cw - 30, y + ch - 32), in, c.t, SkyArt::Detail::Hero);
            rt->DrawTextW(c.label, UINT32(wcslen(c.label)), label.Get(), D2D1::RectF(x, y + ch - 26, x + cw, y + ch - 6), text.Get());
            x += cw + pad;
        }
        y += ch + pad;
    }
    // The collapsed-pill size, on a pill.
    rt->DrawTextW(L"Collapsed pill (22 px)", 22, title.Get(), D2D1::RectF(pad, y, width, y + 24), text.Get());
    y += 28;
    for (int r = 0; r < miniRows; ++r) {
        float x = pad;
        for (int i = 0; i < cols; ++i) {
            const Cell& c = rows[size_t(r * 3)][size_t(i)];
            const D2D1_RECT_F pill = D2D1::RectF(x, y, x + cw, y + 34);
            rt->FillRoundedRectangle(D2D1::RoundedRect(pill, 17, 17), card.Get());
            SkyArt::DrawScene(p, D2D1::RectF(x + 12, y + 6, x + 34, y + 28), MakeInput(c), c.t, SkyArt::Detail::Mini);
            rt->DrawTextW(L"17°", 3, title.Get(), D2D1::RectF(x + 40, y + 5, x + 90, y + 30), text.Get());
            x += cw + pad;
        }
        y += 42;
    }
    // Animation: three moments of heavy rain, snow, a storm and wind.
    rt->DrawTextW(L"Frames 0.0 s / 0.25 s / 0.5 s", 29, title.Get(), D2D1::RectF(pad, y, width, y + 24), text.Get());
    y += 28;
    const Cell anim[] = {{L"", Scene::Rain, 3, 0, P::Day, 0, false, true, 0}, {L"", Scene::Snow, 2, 0, P::Night, 0.6, true, true, 0},
                         {L"", Scene::Clear, 1, SkyCore::kWindy | SkyCore::kGale, P::Golden, 0, false, true, 0}};
    float x = pad;
    for (const Cell& base : anim) {
        for (int f = 0; f < 3; ++f) {
            if (x + cw > width) break;
            Cell c = base;
            c.t = 3.0 + 0.25 * f;
            const D2D1_RECT_F cell = D2D1::RectF(x, y, x + cw * 0.85f, y + ch * 0.8f);
            rt->FillRoundedRectangle(D2D1::RoundedRect(cell, 16, 16), card.Get());
            SkyArt::DrawScene(p, D2D1::RectF(x + 20, y + 6, x + cw * 0.85f - 20, y + ch * 0.8f - 6), MakeInput(c), c.t, SkyArt::Detail::Hero);
            x += cw * 0.85f + pad * 0.5f;
        }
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
    printf("draw 0x%08lx save 0x%08lx strike at %.2f s\n", (unsigned long)drawn, (unsigned long)saved, strike);
    return SUCCEEDED(drawn) && SUCCEEDED(saved) ? 0 : 1;
}
