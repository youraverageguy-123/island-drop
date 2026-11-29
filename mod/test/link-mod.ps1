# Builds the whole mod into a DLL the way Windhawk does (its @compilerOptions + windhawk.lib), to catch
# link errors a syntax check can't see. The DLL is thrown away. powershell -File mod\test\link-mod.ps1
$ErrorActionPreference = "Stop"
$mod = Join-Path $PSScriptRoot "..\dynamic-island-for-windows.wh.cpp"
$compiler = if ($env:WINDHAWK_COMPILER) { $env:WINDHAWK_COMPILER } else { "C:\Program Files\Windhawk\Compiler" }
$cc = Join-Path $compiler "bin\clang++.exe"
$api = Join-Path $compiler "include\windhawk_api.h"
$lib = Get-ChildItem "C:\Program Files\Windhawk\Engine" -Recurse -Filter windhawk.lib |
  Where-Object { $_.FullName -match "\\64\\" } | Sort-Object FullName -Descending | Select-Object -First 1
if (-not $lib) { throw "windhawk.lib (64-bit) not found" }
$header = (Select-String -Path $mod -Pattern "^// @compilerOptions\s+(.*)$" | Select-Object -First 1).Matches[0].Groups[1].Value
$options = $header -split '\s+' | Where-Object { $_ }
$out = Join-Path $env:TEMP "island-mod-link-test.dll"
$clangArgs = @("-x", "c++", "-std=c++23", "-target", "x86_64-w64-mingw32", "-O2", "-shared", "-DUNICODE", "-D_UNICODE",
  "-DWINVER=0x0A00", "-D_WIN32_WINNT=0x0A00", "-D_WIN32_IE=0x0A00", "-DNTDDI_VERSION=0x0A000008",
  "-D__USE_MINGW_ANSI_STDIO=0", "-DWH_MOD", '-DWH_MOD_ID=L\"dynamic-island-for-windows-fork\"',
  '-DWH_MOD_VERSION=L\"1.4.0\"', "-include", $api, $mod, "-x", "none", $lib.FullName) + $options + @("-o", $out)
$ErrorActionPreference = "Continue"   # clang writes warnings to stderr
$t = Measure-Command { $log = & $cc @clangArgs 2>&1 | Out-String }
$errors = ([regex]::Matches($log, "error:|undefined symbol|undefined reference")).Count
($log -split "`n" | Select-String "error|undefined" | Select-Object -First 20) | ForEach-Object { $_.Line }
$ok = (Test-Path $out) -and $errors -eq 0
"link: $(if ($ok) { 'OK' } else { 'FAILED' })  ($([int]$t.TotalSeconds)s, $([int]((Get-Item $out -ErrorAction SilentlyContinue).Length / 1KB)) KB)"
Remove-Item $out -ErrorAction SilentlyContinue
if (-not $ok) { exit 1 }
