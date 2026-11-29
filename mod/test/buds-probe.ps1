# Builds and runs the Galaxy Buds probe (see buds-probe.cpp). Read-only unless -Noise is given.
#   powershell -File mod\test\buds-probe.ps1 [-Seconds 30] [-Noise 0|1|2] [-Name Buds] [-Raw "132:01","132:00"]
param([int]$Seconds = 30, [int]$Noise = -1, [string]$Name = "Buds", [switch]$EqTable, [string[]]$Raw = @())
$ErrorActionPreference = "Stop"
$here = Split-Path -Parent $MyInvocation.MyCommand.Path
$cc = "C:\Program Files\Windhawk\Compiler\bin\clang++.exe"
New-Item -ItemType Directory -Force (Join-Path $here "build") | Out-Null
$exe = Join-Path $here "build\buds-probe.exe"
& $cc -target x86_64-w64-mingw32 -std=c++23 -O1 -municode -static -DUNICODE -D_UNICODE -D_WIN32_WINNT=0x0A00 `
    -Wall -Wextra (Join-Path $here "buds-probe.cpp") -o $exe -lws2_32 -lbthprops
if ($LASTEXITCODE -ne 0) { throw "build failed" }
$runArgs = @("--seconds", $Seconds, "--name", $Name)
if ($Noise -ge 0) { $runArgs += @("--noise", $Noise) }
if ($EqTable) { $runArgs += "--eq-table" }
foreach ($r in $Raw) { $runArgs += @("--raw", $r) }
& $exe @runArgs
