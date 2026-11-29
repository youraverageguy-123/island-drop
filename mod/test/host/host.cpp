// Runs the Dynamic Island mod as a plain program, for live testing outside Windhawk.
//   island-host.exe <path to mod .wh.cpp> <dir for storage + island-host.ini + island-host.log>
// Settings: defaults are read from the mod's own ==WindhawkModSettings== block, then
// overridden by "Group.Key=value" lines in island-host.ini. Stop it by creating "stop" in the dir.
#define WIN32_LEAN_AND_MEAN
#define NOMINMAX
#include <windows.h>

#include <cstdarg>
#include <cstdio>
#include <filesystem>
#include <fstream>
#include <map>
#include <mutex>
#include <sstream>
#include <string>

BOOL WhTool_ModInit();
void WhTool_ModUninit();

namespace {

std::mutex g_lock;
std::map<std::wstring, std::wstring> g_settings;
std::map<std::wstring, int> g_values;
std::wstring g_dir;
FILE* g_log = nullptr;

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
            const std::string key = line.substr(4, colon - 4);
            g_settings[Widen(group + "." + key)] = Widen(Trim(line.substr(colon + 1)));
        }
    }
}

void LoadOverrides() {
    std::ifstream in{std::filesystem::path(g_dir + L"\\island-host.ini")};
    std::string line;
    while (std::getline(in, line)) {
        const size_t eq = line.find('=');
        if (eq == std::string::npos || line[0] == '#') continue;
        g_settings[Widen(Trim(line.substr(0, eq)))] = Widen(Trim(line.substr(eq + 1)));
    }
}

void SaveValues() {
    std::wofstream out{std::filesystem::path(g_dir + L"\\values.txt")};
    for (const auto& kv : g_values) out << kv.first << L"=" << kv.second << L"\n";
}

void LoadValues() {
    std::wifstream in{std::filesystem::path(g_dir + L"\\values.txt")};
    std::wstring line;
    while (std::getline(in, line)) {
        const size_t eq = line.find(L'=');
        if (eq != std::wstring::npos) g_values[line.substr(0, eq)] = _wtoi(line.c_str() + eq + 1);
    }
}

}  // namespace

int Wh_GetIntSetting(PCWSTR valueName, ...) {
    std::lock_guard lock(g_lock);
    const auto it = g_settings.find(valueName);
    if (it == g_settings.end()) return 0;
    if (it->second == L"true") return 1;
    if (it->second == L"false") return 0;
    return _wtoi(it->second.c_str());
}

PCWSTR Wh_GetStringSetting(PCWSTR valueName, ...) {
    std::lock_guard lock(g_lock);
    const auto it = g_settings.find(valueName);
    return _wcsdup(it == g_settings.end() ? L"" : it->second.c_str());
}

void Wh_FreeStringSetting(PCWSTR string) { free(const_cast<wchar_t*>(string)); }

int Wh_GetIntValue(PCWSTR valueName, int defaultValue) {
    std::lock_guard lock(g_lock);
    const auto it = g_values.find(valueName);
    return it == g_values.end() ? defaultValue : it->second;
}

BOOL Wh_SetIntValue(PCWSTR valueName, int value) {
    std::lock_guard lock(g_lock);
    g_values[valueName] = value;
    SaveValues();
    return TRUE;
}

size_t Wh_GetModStoragePath(PWSTR pathBuffer, size_t bufferChars) {
    const std::wstring p = g_dir + L"\\storage";
    CreateDirectoryW(p.c_str(), nullptr);
    if (p.size() + 1 > bufferChars) return 0;
    wcscpy_s(pathBuffer, bufferChars, p.c_str());
    return p.size();
}

BOOL Wh_SetFunctionHook(void*, void*, void**) { return TRUE; }

void HostLog(PCWSTR format, ...) {
    wchar_t buf[2048];
    va_list args;
    va_start(args, format);
    _vsnwprintf_s(buf, _TRUNCATE, format, args);
    va_end(args);
    SYSTEMTIME t;
    GetLocalTime(&t);
    std::lock_guard lock(g_lock);
    if (g_log) {
        fwprintf(g_log, L"%02d:%02d:%02d.%03d %ls\n", t.wHour, t.wMinute, t.wSecond, t.wMilliseconds, buf);
        fflush(g_log);
    }
}

int wmain(int argc, wchar_t** argv) {
    if (argc < 3) {
        fwprintf(stderr, L"usage: island-host <mod.wh.cpp> <dir>\n");
        return 2;
    }
    SetProcessDpiAwarenessContext(DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2);
    g_dir = argv[2];
    CreateDirectoryW(g_dir.c_str(), nullptr);
    _wfopen_s(&g_log, (g_dir + L"\\island-host.log").c_str(), L"a, ccs=UTF-8");
    LoadDefaults(argv[1]);
    LoadOverrides();
    LoadValues();
    HostLog(L"host: %zu settings loaded", g_settings.size());

    if (!WhTool_ModInit()) {
        HostLog(L"host: WhTool_ModInit failed");
        return 1;
    }
    const std::wstring stopFile = g_dir + L"\\stop";
    DeleteFileW(stopFile.c_str());
    while (GetFileAttributesW(stopFile.c_str()) == INVALID_FILE_ATTRIBUTES) Sleep(300);
    DeleteFileW(stopFile.c_str());
    HostLog(L"host: stopping");
    WhTool_ModUninit();
    HostLog(L"host: stopped");
    return 0;
}
