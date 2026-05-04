param(
    [string]$Adb = $env:ANDROID_ADB
)

$ErrorActionPreference = "Stop"
$Root = [System.IO.Path]::GetFullPath("$PSScriptRoot\..")
if (-not $Adb) {
    $DefaultAdb = "F:\temp\MiPad5ColorSet\platform-tools-latest-windows\platform-tools\adb.exe"
    if (Test-Path $DefaultAdb) {
        $Adb = $DefaultAdb
    } else {
        $Command = Get-Command adb -ErrorAction SilentlyContinue
        if ($Command) {
            $Adb = $Command.Source
        }
    }
}
$Apk = Join-Path $Root "android\build\VideoTool-android-debug.apk"
if (-not (Test-Path $Adb)) {
    throw "adb not found. Set ANDROID_ADB, pass -Adb, or add adb to PATH."
}
if (-not (Test-Path $Apk)) {
    & "$PSScriptRoot\build_android.ps1"
    if ($LASTEXITCODE -ne 0) {
        exit $LASTEXITCODE
    }
}
& $Adb devices -l
& $Adb install -r $Apk
if ($LASTEXITCODE -ne 0) {
    Write-Host "adb install was blocked; trying device-side pm install fallback..."
    & $Adb push $Apk /data/local/tmp/VideoTool.apk
    if ($LASTEXITCODE -ne 0) {
        exit $LASTEXITCODE
    }
    & $Adb shell pm install -r /data/local/tmp/VideoTool.apk
    if ($LASTEXITCODE -ne 0) {
        exit $LASTEXITCODE
    }
}
Write-Host "Installed: $Apk"
