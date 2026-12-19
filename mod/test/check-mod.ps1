# Syntax-checks the whole mod with Windhawk's compiler and editor flags, and checks CRLF line endings.
# powershell -File mod\test\check-mod.ps1
$ErrorActionPreference = "Stop"
$mod = Join-Path $PSScriptRoot "..\dynamic-island-for-windows.wh.cpp"
$compiler = if ($env:WINDHAWK_COMPILER) { $env:WINDHAWK_COMPILER } else { "C:\Program Files\Windhawk\Compiler" }
$cc = Join-Path $compiler "bin\clang++.exe"
$api = Join-Path $compiler "include\windhawk_api.h"
$flagsFile = "C:\ProgramData\Windhawk\EditorWorkspace\compile_flags.txt"
$flags = ((Get-Content $flagsFile) -join ' ') -split '\s+' | Where-Object { $_ }
$i = [array]::IndexOf($flags, "-include")
if ($i -ge 0) { $flags[$i + 1] = $api }
$out = & $cc @flags -fsyntax-only $mod 2>&1 | Out-String
# Windhawk also builds the mod for 32-bit processes, where callbacks must be stdcall (a lambda can't be): check that too.
$t = [array]::IndexOf($flags, "x86_64-w64-mingw32")
if ($t -ge 0) {
    $flags32 = @($flags)
    $flags32[$t] = "i686-w64-mingw32"
    $out32 = & $cc @flags32 -fsyntax-only $mod 2>&1 | Out-String
    $out += ($out32 -replace "(?m)^(.*(warning|error):)", "[32-bit] `$1")
}
$warnings = ([regex]::Matches($out, "warning:")).Count
$errors = ([regex]::Matches($out, "error:")).Count
($out -split "`n" | Select-String "warning:|error:" | Select-Object -First 30) | ForEach-Object { $_.Line }
$text = [IO.File]::ReadAllText($mod)
$bare = ([regex]::Matches($text, "(?<!`r)`n")).Count
$bare += ([regex]::Matches($text, "`r(?!`n)")).Count  # a CR without its LF (doubled line endings) counts too
"warnings: $warnings  errors: $errors  bare LF: $bare"
if ($errors -gt 0 -or $bare -gt 0) { exit 1 }
