# Signs the release build for publishing, as android\dist\Island.apk. Run in your own terminal (it asks for the
# release key's password); build first:
#   powershell -File android\tools\gradle.ps1 assembleRelease
#   powershell -File android\tools\sign-release.ps1
#
# Signature scheme v3 uses Island's release key with the rotation proof (island-lineage.bin), so phones with an
# older, debug-signed Island accept it as an update; v1/v2 carry the old key, as v3 key rotation requires.
param([string]$Dir = (Join-Path $env:USERPROFILE ".android"))
$ErrorActionPreference = "Stop"
. (Join-Path $PSScriptRoot "android-tools.ps1")

$project = Split-Path $PSScriptRoot -Parent
$unsigned = Join-Path $project "app\build\outputs\apk\release\app-release-unsigned.apk"
$ks = Join-Path $Dir "island-release.jks"
$lineage = Join-Path $Dir "island-lineage.bin"
$debug = Join-Path $Dir "debug.keystore"
foreach ($f in $unsigned, $ks, $lineage, $debug) {
    if (-not (Test-Path $f)) { throw "Missing $f (build with gradle.ps1 assembleRelease; create the key with new-release-key.ps1)." }
}

# Never an old build under a new number: its version must be the one in build.gradle.kts, and no source newer than it.
$gradle = Get-Content (Join-Path $project "app\build.gradle.kts") -Raw
if ($gradle -notmatch 'versionName\s*=\s*"([0-9.]+)"') { throw "no versionName in app\build.gradle.kts" }
$version = $Matches[1]
$built = (Get-Content (Join-Path (Split-Path $unsigned) "output-metadata.json") -Raw | ConvertFrom-Json).elements[0].versionName
if ($built -ne $version) { throw "the release build is $built, but build.gradle.kts says $version. Run gradle.ps1 assembleRelease first." }
$newer = Get-ChildItem (Join-Path $project "app\src\main") -Recurse -File | Where-Object { $_.LastWriteTime -gt (Get-Item $unsigned).LastWriteTime } | Select-Object -First 1
if ($newer) { throw "$($newer.Name) changed after the release build. Run gradle.ps1 assembleRelease first." }

$dist = Join-Path $project "dist"
New-Item -ItemType Directory -Force $dist | Out-Null
$aligned = Join-Path $project "app\build\outputs\apk\release\app-release-aligned.apk"
$out = Join-Path $dist "Island.apk"
& $Zipalign -p -f 4 $unsigned $aligned
if ($LASTEXITCODE -ne 0) { throw "zipalign failed" }

Write-Host "Signing. apksigner asks for the release key's password."
& $Apksigner sign `
    --ks $debug --ks-pass pass:android --ks-key-alias androiddebugkey `
    --next-signer --ks $ks --ks-key-alias island `
    --lineage $lineage --rotation-min-sdk-version 28 --v4-signing-enabled false `
    --out $out $aligned
if ($LASTEXITCODE -ne 0) { throw "signing failed; dist\Island.apk was not updated" }
Remove-Item $aligned -Force

& $Apksigner verify --verbose --print-certs $out
if ($LASTEXITCODE -ne 0) { throw "the signed APK doesn't verify" }
$sha = (Get-FileHash $out -Algorithm SHA256).Hash.ToLower()

# update.json goes on the release next to the APK: the app reads it to find updates without GitHub's
# rate-limited API (core/Updates.kt parseManifest).
# "news" is what the app's "Island x.y is here" lists: tools\whats-new.txt, first line the version, then one line each.
$news = @()
$list = Join-Path $PSScriptRoot "whats-new.txt"
if (Test-Path $list) {
    $lines = @([IO.File]::ReadAllLines($list) | ForEach-Object { $_.Trim() } | Where-Object { $_ })
    if ($lines.Count -gt 1 -and $lines[0] -eq $version) { $news = @($lines[1..($lines.Count - 1)] | Select-Object -First 5) }
    else { Write-Warning "tools\whats-new.txt is not about $version, so the app won't say what is new." }
}
$manifest = [ordered]@{ version = $version; size = (Get-Item $out).Length; sha256 = $sha; news = $news } | ConvertTo-Json -Compress
if ($manifest.Length -gt 4096) { throw "update.json is too long for the app (tools\whats-new.txt)" }
[IO.File]::WriteAllText((Join-Path $dist "update.json"), $manifest + "`n")

Write-Host ""
Write-Host ("SHA-256 of dist\Island.apk: " + $sha)
Write-Host ("dist\update.json: " + $manifest)
