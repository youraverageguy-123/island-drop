// Measures real lyric sync on this PC: polls SMTC through the mod's PlaybackClock (as the island does)
// and captures the loopback audio, turning it into the same 20 ms voice frames Sync Assist uses.
// Writes build/probe_voice.csv (sec, clock position ms, voice score) and build/probe_readings.csv.
// sync_probe.mjs builds it, runs it while a song plays and lines the voice up against the lyrics.
//   sync_probe.exe <seconds>
#include <windows.h>
#include <audioclient.h>
#include <mmdeviceapi.h>
#include <algorithm>
#include <atomic>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <mutex>
#include <string>
#include <thread>
#include <vector>
#include <winrt/Windows.Foundation.h>
#include <winrt/Windows.Media.Control.h>

#include "build/sync.inc"
#include "build/voicemodel.inc"  // the mod's ==VoiceModel== block (built by the probe's build step)

static double NowSeconds() {
    using clock = std::chrono::steady_clock;
    static const auto start = clock::now();
    return std::chrono::duration<double>(clock::now() - start).count();
}

static std::mutex g_mutex;
static PlaybackClock::State g_clock;
static std::atomic<bool> g_stop{false};
static FILE* g_readings = nullptr;
static int g_packets = 0;

static void SmtcThread() {
    winrt::init_apartment(winrt::apartment_type::multi_threaded);
    using namespace winrt::Windows::Media::Control;
    PlaybackClock::Clock clock;
    auto manager = GlobalSystemMediaTransportControlsSessionManager::RequestAsync().get();
    while (!g_stop) {
        try {
            auto session = manager.GetCurrentSession();
            static bool told = false;
            if (!session && !told) { told = true; printf("no SMTC session\n"); }
            if (session) {
                auto props = session.TryGetMediaPropertiesAsync().get();
                auto tl = session.GetTimelineProperties();
                PlaybackClock::Reading r;
                r.playing = session.GetPlaybackInfo().PlaybackStatus() ==
                            GlobalSystemMediaTransportControlsSessionPlaybackStatus::Playing;
                r.rawPosMs = tl.Position().count() / 10000;
                r.endMs = tl.EndTime().count() / 10000;
                r.stampAgeMs = std::max(0.0, (winrt::clock::now() - tl.LastUpdatedTime()).count() / 10000.0);
                r.nowSec = NowSeconds();
                const std::wstring title = props.Title().c_str();
                r.track = std::hash<std::wstring>{}(title + L"\x1f" + props.Artist().c_str());
                const auto action = clock.Feed(r);
                {
                    std::lock_guard lock(g_mutex);
                    g_clock = clock.state();
                }
                const std::wstring both = title + L"," + std::wstring(props.Artist().c_str());
                char utf8[1024] = {};
                WideCharToMultiByte(CP_UTF8, 0, both.c_str(), -1, utf8, sizeof(utf8) - 1, nullptr, nullptr);
                const double shown = PlaybackClock::PositionMs(clock.state(), r.nowSec);
                fprintf(g_readings, "%.3f,%lld,%.0f,%d,%ls,%.0f,%s\n", r.nowSec, (long long)r.rawPosMs, r.stampAgeMs,
                        r.playing ? 1 : 0, PlaybackClock::ActionName(action), shown, utf8);
                fflush(g_readings);
                static double lastPrint = -10;
                if (r.nowSec - lastPrint > 5) {
                    lastPrint = r.nowSec;
                    printf("%5.0fs  %s  at %.1f s  audio packets %d  %s\n", r.nowSec,
                           r.playing ? "playing" : "paused ", shown / 1000.0, g_packets, utf8);
                    fflush(stdout);
                }
            }
        } catch (winrt::hresult_error const& e) {
            static int n = 0;
            if (n++ < 3) printf("smtc error %08x %ls\n", (unsigned)e.code(), e.message().c_str());
        } catch (...) {
            static int n = 0;
            if (n++ < 3) printf("smtc error\n");
        }
        std::this_thread::sleep_for(std::chrono::milliseconds(250));
    }
}

// Radix-2 FFT, 1024 points.
static void Fft(float* re, float* im, int n) {
    for (int i = 1, j = 0; i < n; ++i) {
        int bit = n >> 1;
        for (; j & bit; bit >>= 1) j ^= bit;
        j ^= bit;
        if (i < j) {
            std::swap(re[i], re[j]);
            std::swap(im[i], im[j]);
        }
    }
    for (int len = 2; len <= n; len <<= 1) {
        const double a = -2 * 3.14159265358979 / len;
        for (int i = 0; i < n; i += len) {
            for (int k = 0; k < len / 2; ++k) {
                const float wr = (float)std::cos(a * k), wi = (float)std::sin(a * k);
                const int p = i + k, q = p + len / 2;
                const float tr = re[q] * wr - im[q] * wi, ti = re[q] * wi + im[q] * wr;
                re[q] = re[p] - tr;
                im[q] = im[p] - ti;
                re[p] += tr;
                im[p] += ti;
            }
        }
    }
}

int main(int argc, char** argv) {
    const double seconds = argc > 1 ? atof(argv[1]) : 60.0;
    CoInitializeEx(nullptr, COINIT_MULTITHREADED);
    CreateDirectoryA("build", nullptr);
    g_readings = fopen("build/probe_readings.csv", "w");
    FILE* voiceOut = fopen("build/probe_voice.csv", "w");
    NowSeconds();
    std::thread smtc(SmtcThread);

    IMMDeviceEnumerator* en = nullptr;
    IMMDevice* dev = nullptr;
    IAudioClient* client = nullptr;
    IAudioCaptureClient* cap = nullptr;
    WAVEFORMATEX* fmt = nullptr;
    if (FAILED(CoCreateInstance(__uuidof(MMDeviceEnumerator), nullptr, CLSCTX_ALL, IID_PPV_ARGS(&en))) ||
        FAILED(en->GetDefaultAudioEndpoint(eRender, eConsole, &dev)) ||
        FAILED(dev->Activate(__uuidof(IAudioClient), CLSCTX_ALL, nullptr, (void**)&client)) ||
        FAILED(client->GetMixFormat(&fmt)) ||
        FAILED(client->Initialize(AUDCLNT_SHAREMODE_SHARED, AUDCLNT_STREAMFLAGS_LOOPBACK, 2000000, 0, fmt, nullptr)) ||
        FAILED(client->GetService(IID_PPV_ARGS(&cap))) || FAILED(client->Start())) {
        printf("loopback capture failed\n");
        g_stop = true;
        smtc.join();
        return 1;
    }
    printf("capturing %.0f s: %lu Hz, %u ch, %u bit\n", seconds, fmt->nSamplesPerSec, fmt->nChannels, fmt->wBitsPerSample);
    const int N = 1024;
    const float rate = (float)fmt->nSamplesPerSec;
    const size_t hop = (size_t)(rate * 0.02f);
    const float binHz = rate / N;
    const int binLo = std::max(1, (int)(250 / binHz)), binHi = std::min(N / 2, (int)(3500 / binHz) + 1);
    std::vector<float> mid(N), side(N), win(N);
    for (int i = 0; i < N; ++i) win[i] = 0.5f - 0.5f * std::cos(6.2831853f * i / (N - 1));
    size_t w = 0, filled = 0, since = 0;
    SyncAssist::VoiceDetector det;
    // The voice model, fed exactly as the island's SyncAssistRunner::FeedModel does.
    FILE* modelOut = fopen("build/probe_model.csv", "w");
    VoiceModel::Detector model;
    if (!model.Load(VoiceModel::kVoiceWeights, VoiceModel::kVoiceValues, VoiceModel::kVoiceConv, VoiceModel::kVoiceHidden)) {
        printf("voice model failed to load\n");
    }
    double modelBase = 0.0;
    int64_t modelSamples = 0;
    int64_t modelPair = -1;
    float modelPairVoice = 0.0f;
    int modelResets = 0;
    std::vector<float> ml, mr;
    std::vector<std::pair<int64_t, float>> mo;
    // Records `seconds` of PLAYING time; waits up to 20 minutes for something to play.
    const double giveUp = NowSeconds() + 1200.0;
    double played = 0.0;
    double lastLoop = NowSeconds();
    bool announced = false;
    LARGE_INTEGER freq;
    QueryPerformanceFrequency(&freq);
    while (played < seconds && NowSeconds() < giveUp) {
        Sleep(10);
        {
            const double t = NowSeconds();
            std::lock_guard lock(g_mutex);
            if (g_clock.playing) {
                played += t - lastLoop;
                if (!announced) {
                    announced = true;
                    printf("playing: recording %.0f s\n", seconds);
                    fflush(stdout);
                }
            }
            lastLoop = t;
        }
        UINT32 packet = 0;
        while (SUCCEEDED(cap->GetNextPacketSize(&packet)) && packet) {
            BYTE* data;
            UINT32 frames;
            DWORD flags;
            UINT64 devPos, qpcPos;
            if (FAILED(cap->GetBuffer(&data, &frames, &flags, &devPos, &qpcPos))) break;
            ++g_packets;
            const double nowSec = NowSeconds();
            double first = nowSec - (double)frames / rate;
            LARGE_INTEGER q;
            QueryPerformanceCounter(&q);
            const double age = ((double)q.QuadPart * 1e7 / freq.QuadPart - (double)qpcPos) / 1e7;
            if (qpcPos && age >= 0 && age < 1) first = nowSec - age;
            PlaybackClock::State clk;
            {
                std::lock_guard lock(g_mutex);
                clk = g_clock;
            }
            const float* x = (const float*)data;
            {
                const double expected = modelBase + (double)modelSamples / std::max(1, model.rate());
                const double slip = first - expected;
                if ((int)rate == model.rate() && modelSamples > 0 && std::fabs(slip) <= 0.5) modelBase += 0.02 * slip;
                if ((int)rate != model.rate() || modelSamples == 0 || std::fabs(slip) > 0.5) {
                    model.Reset((int)rate);
                    modelBase = first;
                    modelSamples = 0;
                    modelPair = -1;
                    ++modelResets;
                }
                ml.resize(frames);
                mr.resize(frames);
                for (UINT32 f = 0; f < frames; ++f) {
                    const bool quiet = (flags & AUDCLNT_BUFFERFLAGS_SILENT) != 0;
                    ml[f] = quiet ? 0.0f : x[f * fmt->nChannels];
                    mr[f] = quiet ? 0.0f : (fmt->nChannels > 1 ? x[f * fmt->nChannels + 1] : ml[f]);
                }
                mo.clear();
                model.Push(ml.data(), mr.data(), frames, &mo);
                modelSamples += frames;
                for (const auto& [t, p] : mo) {
                    if (t % 2 == 0) {
                        modelPair = t / 2;
                        modelPairVoice = p;
                        continue;
                    }
                    if (t / 2 != modelPair) continue;
                    const bool silent = p <= VoiceModel::Detector::kSilent || modelPairVoice <= VoiceModel::Detector::kSilent;
                    const double when = modelBase + ((double)t - 0.5) / VoiceModel::kFps;
                    fprintf(modelOut, "%.4f,%.1f,%.4f,%d,%d\n", when, clk.playing ? PlaybackClock::PositionMs(clk, when) : -1.0,
                            silent ? -1000.0f : 0.5f * (p + modelPairVoice), clk.playing ? 1 : 0, modelResets);
                    modelPair = -1;
                }
            }
            for (UINT32 f = 0; f < frames; ++f) {
                float l = 0, r = 0;
                if (!(flags & AUDCLNT_BUFFERFLAGS_SILENT)) {
                    l = x[f * fmt->nChannels];
                    r = fmt->nChannels > 1 ? x[f * fmt->nChannels + 1] : l;
                }
                mid[w] = 0.5f * (l + r);
                side[w] = 0.5f * (l - r);
                w = (w + 1) % N;
                filled = std::min<size_t>(filled + 1, N);
                if (++since >= hop && filled == (size_t)N) {
                    since = 0;
                    std::vector<float> re(N), im(N), sre(N), sim(N);
                    for (int i = 0; i < N; ++i) {
                        re[i] = mid[(w + i) % N] * win[i];
                        sre[i] = side[(w + i) % N] * win[i];
                    }
                    Fft(re.data(), im.data(), N);
                    Fft(sre.data(), sim.data(), N);
                    double pm = 0, ps = 0, logSum = 0;
                    for (int b = binLo; b < binHi; ++b) {
                        const double m = (double)re[b] * re[b] + (double)im[b] * im[b];
                        pm += m;
                        ps += (double)sre[b] * sre[b] + (double)sim[b] * sim[b];
                        logSum += std::log(m + 1e-12);
                    }
                    const int bins = binHi - binLo;
                    const double flat = pm > 1e-12 ? std::exp(logSum / bins) / (pm / bins) : 1.0;
                    const float v = det.Push(pm, ps, flat);
                    const double t = first + ((double)f - N * 0.5) / rate;
                    fprintf(voiceOut, "%.4f,%.1f,%.3f,%d,%.6g,%.6g,%.4f\n", t,
                            clk.playing ? PlaybackClock::PositionMs(clk, t) : -1.0, v, clk.playing ? 1 : 0, pm, ps, flat);
                }
            }
            cap->ReleaseBuffer(frames);
        }
    }
    printf("packets seen: %d\n", g_packets);
    client->Stop();
    g_stop = true;
    smtc.join();
    fclose(voiceOut);
    fclose(modelOut);
    printf("voice model restarts: %d\n", modelResets);
    fclose(g_readings);
    printf("done\n");
    return 0;
}
