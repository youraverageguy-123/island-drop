// Runs the mod's real Transfers collector (the TrafficCollect block) on this PC and prints what the island would show,
// once a second:   build\transfer_probe.exe [seconds]
// Compare it against the apps' own windows while something downloads. Titles and paths are printed only here, on
// your own console; the mod never logs them.
#define WIN32_LEAN_AND_MEAN
#define NOMINMAX
#include <winsock2.h>
#include <windows.h>
#include <ws2ipdef.h>
#include <iphlpapi.h>
#include <tlhelp32.h>
#include <winioctl.h>
#include <shlobj.h>
#include <shellapi.h>
#include <propsys.h>
#include <wbemidl.h>
#include <bits.h>
#include <appmodel.h>
#include <uiautomation.h>
#include <wrl/client.h>

#include <algorithm>
#include <array>
#include <cmath>
#include <condition_variable>
#include <cstddef>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <cwchar>
#include <memory>
#include <mutex>
#include <set>
#include <string>
#include <string_view>
#include <thread>
#include <unordered_map>
#include <vector>

#include <winrt/base.h>
#include <winrt/Windows.Foundation.h>
#include <winrt/Windows.Foundation.Collections.h>
#include <winrt/Windows.Networking.Connectivity.h>
#include <winrt/Windows.ApplicationModel.Store.Preview.InstallControl.h>

#include "build/transfer_core.inc"
#include "build/traffic_collect.inc"

static std::string Utf8(const std::wstring& w) {
    if (w.empty()) return {};
    const int n = WideCharToMultiByte(CP_UTF8, 0, w.data(), int(w.size()), nullptr, 0, nullptr, nullptr);
    std::string s(size_t(n), '\0');
    WideCharToMultiByte(CP_UTF8, 0, w.data(), int(w.size()), s.data(), n, nullptr, nullptr);
    return s;
}

static const char* PhaseName(TransferCore::Phase p) {
    using TransferCore::Phase;
    switch (p) {
        case Phase::Downloading: return "downloading";
        case Phase::Uploading: return "uploading";
        case Phase::Queued: return "queued";
        case Phase::Allocating: return "allocating";
        case Phase::Verifying: return "verifying";
        case Phase::Installing: return "installing";
        case Phase::Paused: return "paused";
        case Phase::Stalled: return "stalled";
        case Phase::Error: return "error";
        case Phase::Done: return "done";
        case Phase::Seeding: return "seeding";
        case Phase::Syncing: return "syncing";
        case Phase::Copying: return "copying";
        case Phase::Working: return "working";
    }
    return "?";
}

int wmain(int argc, wchar_t** argv) {
    SetConsoleOutputCP(CP_UTF8);
    const int seconds = argc > 1 ? std::max(1, _wtoi(argv[1])) : 30;
    winrt::init_apartment(winrt::apartment_type::multi_threaded);
    TrafficCollect::Collector c;
    if (!c.Init()) printf("per-app counters unavailable (NtQueryInformationProcess missing)\n");
    TrafficCollect::Options opt;
    if (argc > 2) opt.storageFile = argv[2];   // try the saved history: transfer_probe 10 build\transfers.dat
    // A third word: "nohistory" runs with "Remember finished downloads" off; "clear" presses the history page's Clear.
    const std::wstring mode = argc > 3 ? argv[3] : L"";
    if (mode == L"nohistory") opt.keepHistory = false;
    for (int i = 0; i < seconds; ++i) {
        const DWORD start = GetTickCount();
        c.Tick(opt);
        const TrafficCollect::Snapshot& s = c.Get();
        int unit = 0;
        printf("[%2d] tick %lu ms  supported=%d metered=%d  down %s up %s  items %zu\n", i, GetTickCount() - start, s.supported, s.metered,
               Utf8(TransferCore::FormatSpeed(s.down, false, &unit)).c_str(), Utf8(TransferCore::FormatSpeed(s.up, false, &unit)).c_str(), s.items.size());
        for (const auto& it : s.items) {
            printf("     %-11s %3.0f%%  %-10s eta %-12s %s  [%s · %s]%s\n", PhaseName(it.phase), it.progress < 0 ? -1.0 : it.progress * 100.0,
                   Utf8(TransferCore::FormatSpeed(it.rate, false, &unit)).c_str(), Utf8(TransferCore::FormatEta(it.etaSeconds)).c_str(), Utf8(it.title).c_str(),
                   Utf8(it.source).c_str(), Utf8(it.where).c_str(), it.total > 0 ? (" of " + Utf8(TransferCore::FormatSize(it.total))).c_str() : "");
        }
        if (!s.backgroundName.empty()) {
            printf("     background: %s [%s] down %s up %s\n", Utf8(s.backgroundName).c_str(), Utf8(s.backgroundDetail).c_str(), Utf8(TransferCore::FormatSpeed(s.backgroundDown, false, &unit)).c_str(),
                   Utf8(TransferCore::FormatSpeed(s.backgroundUp, false, &unit)).c_str());
        }
        for (const auto& f : c.TakeFinishes()) printf("     FINISHED: %s (%s) %s\n", Utf8(f.title).c_str(), Utf8(f.source).c_str(), Utf8(TransferCore::FormatSize(f.size)).c_str());
        if (i == seconds - 1) {
            printf("today down %s up %s; top apps:", Utf8(TransferCore::FormatSize(double(s.todayDown))).c_str(), Utf8(TransferCore::FormatSize(double(s.todayUp))).c_str());
            for (const auto& a : s.topApps) printf("  %s %s", Utf8(a.name).c_str(), Utf8(TransferCore::FormatSize(double(a.bytes))).c_str());
            printf("\n30 days: %d with a record, down %s up %s\n", s.dayCount, Utf8(TransferCore::FormatSize(double(s.monthDown))).c_str(),
                   Utf8(TransferCore::FormatSize(double(s.monthUp))).c_str());
            printf("history %zu\n", s.finished.size());
            for (const auto& h : s.finished) {
                printf("  H missing=%d game=%d app=%u wall=%llu size=%.0f | %s | %s | %s\n", h.missing, h.game, h.steamAppId, (unsigned long long)h.wall,
                       h.size, Utf8(h.title).c_str(), Utf8(h.path).c_str(), Utf8(h.source).c_str());
            }
        }
        if (i == 0 && mode == L"clear") c.ClearHistory();
        fflush(stdout);
        const DWORD spent = GetTickCount() - start;
        if (spent < 1000) Sleep(1000 - spent);
    }
    c.Shutdown();
    printf("shutdown ok\n");
    return 0;
}
