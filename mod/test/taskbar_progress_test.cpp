// A window whose taskbar button shows progress from 0 to 100% over N seconds, then clears it, for checking that the
// Transfers collector reads taskbar progress (and reports a finish) - run it next to build\transfer_probe.exe:
//   build\taskbar_progress_test.exe [seconds]
#define WIN32_LEAN_AND_MEAN
#include <windows.h>
#include <shobjidl.h>
#include <cstdio>

static LRESULT CALLBACK Proc(HWND h, UINT m, WPARAM w, LPARAM l) {
    if (m == WM_DESTROY) PostQuitMessage(0);
    return DefWindowProcW(h, m, w, l);
}

int wmain(int argc, wchar_t** argv) {
    const int seconds = argc > 1 ? _wtoi(argv[1]) : 30;
    CoInitializeEx(nullptr, COINIT_APARTMENTTHREADED);
    WNDCLASSW wc{};
    wc.lpfnWndProc = Proc;
    wc.hInstance = GetModuleHandleW(nullptr);
    wc.lpszClassName = L"IslandTaskbarProgressTest";
    RegisterClassW(&wc);
    HWND hwnd = CreateWindowW(wc.lpszClassName, L"Island progress test", WS_OVERLAPPEDWINDOW, 100, 100, 360, 120, nullptr, nullptr, wc.hInstance, nullptr);
    ShowWindow(hwnd, SW_SHOWNOACTIVATE);
    ITaskbarList3* tb = nullptr;
    if (FAILED(CoCreateInstance(CLSID_TaskbarList, nullptr, CLSCTX_INPROC_SERVER, IID_PPV_ARGS(&tb))) || FAILED(tb->HrInit())) return 1;
    const DWORD start = GetTickCount();
    MSG msg;
    for (;;) {
        while (PeekMessageW(&msg, nullptr, 0, 0, PM_REMOVE)) {
            if (msg.message == WM_QUIT) return 0;
            DispatchMessageW(&msg);
        }
        const double f = double(GetTickCount() - start) / (seconds * 1000.0);
        if (f >= 1.0) break;
        tb->SetProgressState(hwnd, TBPF_NORMAL);
        tb->SetProgressValue(hwnd, ULONGLONG(f * 1000), 1000);
        Sleep(200);
    }
    tb->SetProgressValue(hwnd, 1000, 1000);
    Sleep(600);
    tb->SetProgressState(hwnd, TBPF_NOPROGRESS);
    printf("done\n");
    Sleep(4000);
    tb->Release();
    DestroyWindow(hwnd);
    return 0;
}
