# Runs Gradle for the Island Android app with the JDK and SDK set up.
#   powershell -File android\tools\gradle.ps1 assembleRelease
#   powershell -File android\tools\gradle.ps1 testDebugUnitTest      ($env:BASE = a running relay for the e2e tests)
# Java's local "Unix domain" sockets fail when the temp folder path contains a space (a user folder like
# "C:\Users\First Last"), which breaks Gradle on Windows; they are pointed at C:\Windows\Temp instead.
param([Parameter(ValueFromRemainingArguments = $true)] [string[]] $Tasks)
$ErrorActionPreference = "Stop"
$project = Split-Path $PSScriptRoot -Parent
if (-not $env:JAVA_HOME) {
  $jdk = Get-ChildItem "C:\Program Files\Android\openjdk", "C:\Program Files\Android\Android Studio\jbr" -Directory -ErrorAction SilentlyContinue |
    Where-Object { Test-Path (Join-Path $_.FullName "bin\java.exe") } | Select-Object -First 1
  if (-not $jdk) { $jdk = Get-ChildItem "C:\Program Files\Android\openjdk" -Directory -ErrorAction SilentlyContinue | Select-Object -First 1 }
  if ($jdk) { $env:JAVA_HOME = $jdk.FullName }
}
if (-not $env:ANDROID_HOME) { $env:ANDROID_HOME = Join-Path $env:LOCALAPPDATA "Android\Sdk" }
$local = Join-Path $project "local.properties"
if (-not (Test-Path $local)) {
  [IO.File]::WriteAllText($local, "sdk.dir=" + $env:ANDROID_HOME.Replace('\', '\\').Replace(':', '\:') + "`n")
}
$env:JAVA_TOOL_OPTIONS = "-Djdk.net.unixdomain.tmpdir=C:\Windows\Temp"
$wrapper = Join-Path $project "gradlew.bat"
$gradle = if (Test-Path $wrapper) { $wrapper } else { Join-Path $env:LOCALAPPDATA "Android\tools\gradle-8.11.1\bin\gradle.bat" }
Push-Location $project
try {
  # Output goes to a log file, not a pipe: the Gradle daemon outlives the build and would otherwise keep a
  # caller's pipe open forever.
  $log = Join-Path $project "build\gradle-last.log"
  New-Item -ItemType Directory -Force (Split-Path $log) | Out-Null
  & cmd /c "`"$gradle`" $($Tasks -join ' ') > `"$log`" 2>&1"
  $code = $LASTEXITCODE
  Get-Content $log | Where-Object { $_ -notmatch "Picked up JAVA_TOOL_OPTIONS" }
  exit $code
} finally {
  Pop-Location
}
