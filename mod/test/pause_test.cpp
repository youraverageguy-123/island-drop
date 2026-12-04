// The Transfers pause (the TransferPause block) against a real, fast TCP flow:
//   build\pause_test.exe <flow_client.exe> <server ip> <port A> <port B>
// Two "python3 flow.py serve" servers must be listening in WSL on those ports (a job's speed limit doesn't apply to
// loopback, so the flow has to cross a real network adapter). flow_client.exe stands in for a download app.
//   1. An app put in its job before it connects: pausing slows it to a trickle without freezing it, resuming brings
//      it back at full speed, and an island that restarts lifts a limit the earlier run left down.
//   2. An app that was already downloading when it was put in its job: the limit can't hold its connection, so the
//      island resets it; the app reconnects (as download apps do), now under the limit. Then freezing, the fallback
//      for an app whose connections can't be reset, on the same app.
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
#include <functional>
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

// The freezer keeps its list of frozen processes in the mod's storage folder: here, the build folder.
static BOOL Wh_GetModStoragePath(wchar_t* out, size_t n) {
    const DWORD got = GetCurrentDirectoryW(DWORD(n), out);
    if (got == 0 || got + 8 >= n) return FALSE;
    wcscat_s(out, n, L"\\build");
    return TRUE;
}

#include "build/transfer_pause.inc"

static int g_failed = 0;
static void Check(bool ok, const char* what) {
    printf("%s %s\n", ok ? "ok  " : "FAIL", what);
    if (!ok) ++g_failed;
    fflush(stdout);
}

struct Client {
    PROCESS_INFORMATION pi{};
    TrafficCollect::PausableProc proc;
};

static bool Start(const std::wstring& client, const std::wstring& ip, const std::wstring& port, int seconds, int delay, Client* out,
                  bool reconnect = false) {
    std::wstring cmd = L"\"" + client + L"\" " + ip + L" " + port + L" " + std::to_wstring(seconds) + L" " + std::to_wstring(delay);
    if (reconnect) cmd += L" reconnect";
    STARTUPINFOW si{};
    si.cb = sizeof(si);
    if (!CreateProcessW(nullptr, cmd.data(), nullptr, nullptr, FALSE, CREATE_NO_WINDOW, nullptr, nullptr, &si, &out->pi)) return false;
    FILETIME c{}, e{}, k{}, u{};
    GetProcessTimes(out->pi.hProcess, &c, &e, &k, &u);
    wchar_t path[MAX_PATH * 2] = {};
    DWORD n = ARRAYSIZE(path);
    QueryFullProcessImageNameW(out->pi.hProcess, 0, path, &n);
    out->proc = {out->pi.dwProcessId, (uint64_t(c.dwHighDateTime) << 32) | c.dwLowDateTime, TransferCore::LowerStr(std::wstring(path, n))};
    return true;
}

int wmain(int argc, wchar_t** argv) {
    SetConsoleOutputCP(CP_UTF8);
    if (argc < 5) {
        printf("usage: pause_test <flow_client.exe> <server ip> <port A> <port B>\n");
        return 2;
    }
    winrt::init_apartment(winrt::apartment_type::multi_threaded);
    TrafficCollect::Collector collector;
    collector.Init();
    TrafficCollect::Options opt;
    TransferPauser& island = g_transferPauser;
    std::vector<TrafficCollect::PausableProc> procs;
    // One second: the collector's counters, then the pauser, as the Transfers thread does.
    const auto tick = [&](TransferPauser& p) {
        Sleep(1000);
        collector.Tick(opt);
        p.Tick(procs, [&](const std::wstring& k) { return collector.AppRate(k); }, [&](const std::wstring& k) { return collector.AppBytes(k); }, true);
    };
    std::wstring key;
    // Bytes per second over the next `seconds` seconds (both ways, the app's counters).
    const auto rateOver = [&](TransferPauser& p, int seconds) {
        const uint64_t a = collector.AppBytes(key);
        const double t0 = TrafficCollect::Now();
        for (int i = 0; i < seconds; ++i) tick(p);
        return double(collector.AppBytes(key) - a) / std::max(0.5, TrafficCollect::Now() - t0);
    };
    const double fast = 20e6;   // the WSL flow runs at 150-200 MB/s; anything over 20 MB/s is "full speed"

    // 1. Put in its job before it connects (it waits 4 s).
    Client a;
    Check(Start(argv[1], argv[2], argv[3], 60, 4, &a), "the first test client starts");
    key = a.proc.key;
    procs = {a.proc};
    collector.Tick(opt);
    island.Tick(procs, [&](const std::wstring& k) { return collector.AppRate(k); }, [&](const std::wstring& k) { return collector.AppBytes(k); }, true);
    Check(island.Parked(key) == 1, "a download app is put in its job as soon as it's seen");
    for (int i = 0; i < 6; ++i) tick(island);
    const double before = rateOver(island, 2);
    printf("     flowing at %.0f MB/s\n", before / 1e6);
    Check(before > fast, "the test flow runs at full speed while the app is in its job (job limit 10 GB/s)");
    island.Toggle(key, true);
    Check(island.IsPaused(key), "the pause button shows paused at once");
    for (int i = 0; i < 5; ++i) tick(island);
    const double paused = rateOver(island, 4);
    printf("     paused at %.1f KB/s\n", paused / 1024);
    Check(paused < 1e6 && island.IsPaused(key) && !island.IsFrozen(key), "pausing slows the app to a trickle without freezing it");
    island.Toggle(key, true);
    Check(!island.IsPaused(key), "the pause button shows resumed at once");
    tick(island);
    const double resumed = rateOver(island, 2);
    printf("     resumed at %.0f MB/s\n", resumed / 1e6);
    Check(resumed > fast, "a resume is back to full speed within 3 seconds");

    // An island that stops while the app is paused, then starts again: the new run finds the job by its name.
    island.Toggle(key, true);
    for (int i = 0; i < 4; ++i) tick(island);
    Check(rateOver(island, 2) < 1e6, "paused again (before the island 'stops')");
    auto restarted = std::make_unique<TransferPauser>();
    tick(*restarted);
    const double recovered = rateOver(*restarted, 3);
    printf("     after the restart: %.0f MB/s\n", recovered / 1e6);
    Check(restarted->Parked(key) == 1 && recovered > fast, "a restarted island lifts the limit an earlier run left down");
    TerminateProcess(a.pi.hProcess, 0);
    WaitForSingleObject(a.pi.hProcess, 5000);
    procs.clear();
    tick(*restarted);
    tick(island);
    Check(restarted->Parked(key) == 0, "an app that ended is forgotten");

    // 2. Already downloading when it's first seen: its connection predates the job, so pausing resets it.
    TransferPauser& late = *restarted;
    Client b;
    Check(Start(argv[1], argv[2], argv[4], 90, 0, &b, true), "the second test client starts");
    key = b.proc.key;
    for (int i = 0; i < 4; ++i) tick(late);
    procs = {b.proc};
    tick(late);
    Check(late.Parked(key) == 1, "the second client is put in its job while it downloads");
    for (int i = 0; i < 3; ++i) tick(late);
    const double b0 = rateOver(late, 2);
    printf("     flowing at %.0f MB/s\n", b0 / 1e6);
    Check(b0 > fast, "the already-running flow isn't slowed by the job");
    late.Toggle(key, true);
    for (int i = 0; i < 12; ++i) tick(late);
    const double reset = rateOver(late, 4);
    printf("     after the reset: %.1f KB/s\n", reset / 1024);
    Check(late.IsPaused(key) && !late.IsFrozen(key) && reset < 1e6,
          "a download the limit can't hold has its connection reset, and is held to a trickle without freezing");
    late.Toggle(key, true);
    tick(late);
    const double back = rateOver(late, 3);
    printf("     resumed at %.0f MB/s\n", back / 1e6);
    Check(!late.IsPaused(key) && back > fast, "a resume after the reset is back to full speed");
    late.Toggle(key, true);
    for (int i = 0; i < 4; ++i) tick(late);
    Check(rateOver(late, 2) < 1e6 && !late.IsFrozen(key), "a second pause holds at once (its connection is under the limit now)");
    late.Toggle(key, true);
    for (int i = 0; i < 2; ++i) tick(late);

    // The fallback: freezing. A frozen app stays frozen while its window isn't brought forward, and moves nothing.
    Check(g_transferFreezer.Freeze(key), "the app can be frozen");
    g_transferFreezer.Tick();
    Check(g_transferFreezer.IsFrozen(key), "a frozen app stays frozen until it's switched to or resumed");
    for (int i = 0; i < 2; ++i) tick(late);   // Windows still takes in what fits the app's receive buffer
    const double frozen = rateOver(late, 3);
    printf("     frozen at %.1f KB/s\n", frozen / 1024);
    Check(frozen < 1e6, "the frozen app moves nothing");
    g_transferFreezer.Resume(key);
    const double thawed = rateOver(late, 3);
    printf("     resumed at %.0f MB/s\n", thawed / 1e6);
    Check(!g_transferFreezer.IsFrozen(key) && thawed > fast, "resuming unfreezes it, back to full speed");

    // The island stops: nothing is left paused or frozen.
    late.Toggle(key, true);
    tick(late);
    late.Close();
    island.Close();
    Check(!g_transferFreezer.IsFrozen(key), "stopping the island leaves nothing frozen");
    // With every island handle closed, the app's own copy keeps the job's name, so the next start finds it.
    const std::wstring name = TransferPauser::JobName(key);
    HANDLE kept = OpenJobObjectW(JOB_OBJECT_QUERY, FALSE, name.c_str());
    Check(kept != nullptr, "the job outlives the island (the app holds it)");
    if (kept) CloseHandle(kept);
    TerminateProcess(b.pi.hProcess, 0);
    WaitForSingleObject(b.pi.hProcess, 5000);
    Sleep(200);
    HANDLE gone = OpenJobObjectW(JOB_OBJECT_QUERY, FALSE, name.c_str());
    Check(gone == nullptr, "and goes away with the app");
    if (gone) CloseHandle(gone);
    collector.Shutdown();
    printf(g_failed ? "%d pause checks failed\n" : "all pause checks passed\n", g_failed);
    return g_failed ? 1 : 0;
}
