// Stand-in for windhawk_api.h so the mod can run as a normal program for live testing.
// Force-included into the mod's translation unit by build-host.mjs; implemented in host.cpp.
#pragma once
#include <windows.h>

#define WH_MOD_ID L"dynamic-island-for-windows-fork"
#define WH_MOD_VERSION L"1.4.0"

int Wh_GetIntSetting(PCWSTR valueName, ...);
PCWSTR Wh_GetStringSetting(PCWSTR valueName, ...);
void Wh_FreeStringSetting(PCWSTR string);
int Wh_GetIntValue(PCWSTR valueName, int defaultValue);
BOOL Wh_SetIntValue(PCWSTR valueName, int value);
size_t Wh_GetStringValue(PCWSTR valueName, PWSTR stringBuffer, size_t bufferChars);
BOOL Wh_SetStringValue(PCWSTR valueName, PCWSTR value);
size_t Wh_GetModStoragePath(PWSTR pathBuffer, size_t bufferChars);
BOOL Wh_SetFunctionHook(void* targetFunction, void* hookFunction, void** originalFunction);
void HostLog(PCWSTR format, ...);
#define Wh_Log(message, ...) HostLog(message, ##__VA_ARGS__)
