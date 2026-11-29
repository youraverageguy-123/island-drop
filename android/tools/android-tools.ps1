# Finds the JDK and the Android SDK build tools for the signing scripts. Dot-sourced; sets $Keytool, $Apksigner (a
# script block, called like a program) and $Zipalign.
if (-not $env:JAVA_HOME) {
    $jdk = Get-ChildItem "C:\Program Files\Android\openjdk", "C:\Program Files\Android\Android Studio\jbr" -Directory -ErrorAction SilentlyContinue |
        Where-Object { Test-Path (Join-Path $_.FullName "bin\java.exe") } | Select-Object -First 1
    if (-not $jdk) {
        $jdk = Get-ChildItem "C:\Program Files\Android\openjdk" -Directory -ErrorAction SilentlyContinue |
            ForEach-Object { Get-ChildItem $_.FullName -Directory } | Where-Object { Test-Path (Join-Path $_.FullName "bin\java.exe") } |
            Select-Object -First 1
    }
    if ($jdk) { $env:JAVA_HOME = $jdk.FullName }
}
if (-not $env:JAVA_HOME -or -not (Test-Path (Join-Path $env:JAVA_HOME "bin\keytool.exe"))) { throw "No JDK found; set JAVA_HOME." }
$Keytool = Join-Path $env:JAVA_HOME "bin\keytool.exe"
$Java = Join-Path $env:JAVA_HOME "bin\java.exe"

# apksigner and zipalign: from the Android SDK if this shell can see it, otherwise the copies gradle.ps1 keeps in
# android\build\signing-tools (the SDK may live somewhere only the build's own shell sees).
$sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { Join-Path $env:LOCALAPPDATA "Android\Sdk" }
$bt = Get-ChildItem (Join-Path $sdk "build-tools") -Directory -ErrorAction SilentlyContinue |
    Sort-Object { [version]($_.Name -replace '[^0-9.].*$', '') } | Select-Object -Last 1
$toolDir = if ($bt -and (Test-Path (Join-Path $bt.FullName "lib\apksigner.jar"))) { $bt.FullName } else {
    Join-Path (Split-Path $PSScriptRoot -Parent) "build\signing-tools"
}
$ApksignerJar = @((Join-Path $toolDir "lib\apksigner.jar"), (Join-Path $toolDir "apksigner.jar")) |
    Where-Object { Test-Path $_ } | Select-Object -First 1
$Zipalign = Join-Path $toolDir "zipalign.exe"
if (-not $ApksignerJar -or -not (Test-Path $Zipalign)) {
    throw "apksigner / zipalign not found (looked in $sdk and $toolDir). Build once with android\tools\gradle.ps1, which puts copies there."
}
# Called like a program: & $Apksigner sign ...
$Apksigner = { & $Java -jar $ApksignerJar @args }
