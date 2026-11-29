# Creates Island's release signing key, and the proof that links it to the old debug key (APK Signature Scheme v3
# key rotation), so phones that have the debug-signed Island accept the next version as an update. Run it ONCE, in
# your own terminal (it asks for a new password):
#   powershell -File android\tools\new-release-key.ps1
#
# Afterwards back up island-release.jks and island-lineage.bin (in %USERPROFILE%\.android) somewhere offline and
# keep the password in your password manager. Without them no later version can update the installed app.
param([string]$Dir = (Join-Path $env:USERPROFILE ".android"))
$ErrorActionPreference = "Stop"
. (Join-Path $PSScriptRoot "android-tools.ps1")

$ks = Join-Path $Dir "island-release.jks"
$lineage = Join-Path $Dir "island-lineage.bin"
$debug = Join-Path $Dir "debug.keystore"
if (Test-Path $ks) { throw "$ks already exists. Not overwriting a signing key." }
if (Test-Path $lineage) { throw "$lineage already exists. Not overwriting it." }
if (-not (Test-Path $debug)) { throw "$debug is missing: it signed the Island already on phones, and is needed once to link the new key." }

Write-Host ""
Write-Host "Choose a strong password for Island's release key (16+ characters; keytool asks twice)."
Write-Host "You type it for every release, so keep it in your password manager."
Write-Host ""
& $Keytool -genkeypair -keystore $ks -storetype PKCS12 -alias island -keyalg RSA -keysize 4096 -validity 10950 -dname "CN=Island"
if ($LASTEXITCODE -ne 0 -or -not (Test-Path $ks)) { throw "keytool failed; nothing was created." }

Write-Host ""
Write-Host "Now linking the old debug key to the new one. apksigner asks for the NEW password once more."
# The old key keeps the app's data and permissions, but can never again sign an update (rollback off): once a phone
# has a version signed this way, an APK signed only with the public debug key is refused.
& $Apksigner rotate --out $lineage `
    --old-signer --ks $debug --ks-pass pass:android --ks-key-alias androiddebugkey `
    --set-installed-data true --set-shared-uid true --set-permission true --set-rollback false --set-auth true `
    --new-signer --ks $ks --ks-key-alias island
if ($LASTEXITCODE -ne 0 -or -not (Test-Path $lineage)) {
    Remove-Item $ks -Force
    throw "apksigner rotate failed; the new key was removed again so you can start over."
}

& $Apksigner lineage --in $lineage --print-certs
Write-Host ""
Write-Host "Done. Back these up offline now (a USB stick, or your password manager's file storage):"
Write-Host "  $ks"
Write-Host "  $lineage"
Write-Host "  $debug   (still needed: it signs the older half of every release)"
Write-Host "and keep the password in your password manager. Never commit them."
