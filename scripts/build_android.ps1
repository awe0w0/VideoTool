param(
    [string]$DevRoot = $env:VIDEOTOOL_ANDROID_DEV_ROOT,
    [string]$Sdk = $env:ANDROID_HOME,
    [string]$Jdk = $env:JAVA_HOME,
    [string]$KeyStore = $env:VIDEOTOOL_ANDROID_KEYSTORE
)

$ErrorActionPreference = "Stop"

$Root = [System.IO.Path]::GetFullPath("$PSScriptRoot\..")
$AndroidRoot = Join-Path $Root "android"
$DefaultDevRoot = "F:\temp\MiPad5ColorSet\dev"
if (-not $DevRoot -and (Test-Path $DefaultDevRoot)) {
    $DevRoot = $DefaultDevRoot
}
if (-not $Sdk -and $DevRoot) {
    $Sdk = Join-Path $DevRoot "android-sdk"
}
if (-not $Jdk -and $DevRoot) {
    $Jdk = Join-Path $DevRoot "jdk17\jdk-17.0.15+6"
}
if (-not $KeyStore -and $DevRoot) {
    $KeyStore = Join-Path $DevRoot "debug.keystore"
}
if (-not $Sdk) {
    throw "Missing Android SDK. Set ANDROID_HOME or pass -Sdk."
}
if (-not $Jdk) {
    throw "Missing JDK 17. Set JAVA_HOME or pass -Jdk."
}
$BuildTools = Join-Path $Sdk "build-tools\35.0.0\android-15"
$AndroidJar = Join-Path $Sdk "platforms\android-35\android.jar"
$Aapt2 = Join-Path $BuildTools "aapt2.exe"
$D8 = Join-Path $BuildTools "d8.bat"
$Zipalign = Join-Path $BuildTools "zipalign.exe"
$ApkSigner = Join-Path $BuildTools "apksigner.bat"
$Javac = Join-Path $Jdk "bin\javac.exe"
$Jar = Join-Path $Jdk "bin\jar.exe"

$env:JAVA_HOME = $Jdk
$env:ANDROID_HOME = $Sdk

function Invoke-Checked {
    param(
        [Parameter(Mandatory = $true)][string]$FilePath,
        [Parameter(Mandatory = $true)][string[]]$Arguments
    )
    & $FilePath @Arguments
    if ($LASTEXITCODE -ne 0) {
        throw "Command failed ($LASTEXITCODE): $FilePath $($Arguments -join ' ')"
    }
}

foreach ($Path in @($AndroidJar, $Aapt2, $D8, $Zipalign, $ApkSigner, $Javac, $Jar, $KeyStore)) {
    if (-not (Test-Path $Path)) {
        throw "Missing Android build dependency: $Path"
    }
}

$Sample = Join-Path $Root "samples\sample.mp4"
$Assets = Join-Path $AndroidRoot "assets"
$AssetSample = Join-Path $Assets "sample.mp4"
if (-not (Test-Path $Sample)) {
    throw "Missing sample video: $Sample. Run scripts\download_sample.ps1 first."
}
New-Item -ItemType Directory -Force -Path $Assets | Out-Null
Copy-Item -Force $Sample $AssetSample

$Build = Join-Path $AndroidRoot "build"
$Compiled = Join-Path $Build "compiled.zip"
$Gen = Join-Path $Build "gen"
$Classes = Join-Path $Build "classes"
$Dex = Join-Path $Build "dex"
$Unsigned = Join-Path $Build "unsigned.apk"
$Aligned = Join-Path $Build "aligned.apk"
$Signed = Join-Path $Build "VideoTool-android-debug.apk"
$SourcesList = Join-Path $Build "sources.txt"
$ClassesJar = Join-Path $Build "classes.jar"

if (Test-Path $Build) {
    $Resolved = [System.IO.Path]::GetFullPath($Build)
    if (-not $Resolved.StartsWith($AndroidRoot, [System.StringComparison]::OrdinalIgnoreCase)) {
        throw "Refusing to clean unexpected build directory: $Resolved"
    }
    Remove-Item -Recurse -Force -LiteralPath $Build
}
New-Item -ItemType Directory -Force -Path $Build, $Gen, $Classes, $Dex | Out-Null

Invoke-Checked $Aapt2 @("compile", "--dir", (Join-Path $AndroidRoot "res"), "-o", $Compiled)
Invoke-Checked $Aapt2 @(
    "link",
    "-I", $AndroidJar,
    "--manifest", (Join-Path $AndroidRoot "AndroidManifest.xml"),
    "--java", $Gen,
    "-A", $Assets,
    "--min-sdk-version", "26",
    "--target-sdk-version", "35",
    "-o", $Unsigned,
    $Compiled
)

Get-ChildItem -Path (Join-Path $AndroidRoot "src") -Recurse -Filter "*.java" | ForEach-Object { $_.FullName } | Set-Content -Encoding ASCII $SourcesList
Get-ChildItem -Path $Gen -Recurse -Filter "*.java" | ForEach-Object { $_.FullName } | Add-Content -Encoding ASCII $SourcesList

Invoke-Checked $Javac @("-encoding", "UTF-8", "-source", "8", "-target", "8", "-bootclasspath", $AndroidJar, "-classpath", $AndroidJar, "-d", $Classes, "@$SourcesList")
Invoke-Checked $Jar @("cf", $ClassesJar, "-C", $Classes, ".")
Invoke-Checked $D8 @("--release", "--min-api", "26", "--output", $Dex, $ClassesJar)
Invoke-Checked $Jar @("uf", $Unsigned, "-C", $Dex, "classes.dex")
Invoke-Checked $Zipalign @("-f", "4", $Unsigned, $Aligned)
Invoke-Checked $ApkSigner @(
    "sign",
    "--ks", $KeyStore,
    "--ks-key-alias", "androiddebugkey",
    "--ks-pass", "pass:android",
    "--key-pass", "pass:android",
    "--out", $Signed,
    $Aligned
)
Invoke-Checked $ApkSigner @("verify", "--verbose", $Signed)

Write-Host "Built APK: $Signed"
