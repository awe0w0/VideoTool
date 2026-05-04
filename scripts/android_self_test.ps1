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
$Package = "com.videotool.mobile"
$Activity = "$Package/.MainActivity"

if (-not (Test-Path $Adb)) {
    throw "adb not found. Set ANDROID_ADB, pass -Adb, or add adb to PATH."
}

& "$PSScriptRoot\build_android.ps1"
if ($LASTEXITCODE -ne 0) {
    exit $LASTEXITCODE
}
& $Adb install -r (Join-Path $Root "android\build\VideoTool-android-debug.apk")
if ($LASTEXITCODE -ne 0) {
    Write-Host "adb install was blocked; trying device-side pm install fallback..."
    & $Adb push (Join-Path $Root "android\build\VideoTool-android-debug.apk") /data/local/tmp/VideoTool.apk
    if ($LASTEXITCODE -ne 0) {
        exit $LASTEXITCODE
    }
    & $Adb shell pm install -r /data/local/tmp/VideoTool.apk
    if ($LASTEXITCODE -ne 0) {
        Write-Error "ADB install failed. On HyperOS, enable Developer options > Install via USB / USB debugging (Security settings), then rerun this script."
        exit $LASTEXITCODE
    }
}
& $Adb shell am force-stop $Package
if ($LASTEXITCODE -ne 0) {
    exit $LASTEXITCODE
}
& $Adb shell pm clear $Package | Out-Null
if ($LASTEXITCODE -ne 0) {
    exit $LASTEXITCODE
}
& $Adb shell appops set $Package MANAGE_EXTERNAL_STORAGE allow | Out-Null
& $Adb shell am start -n $Activity --ez runSelfTest true | Out-Null
if ($LASTEXITCODE -ne 0) {
    exit $LASTEXITCODE
}

Write-Host "Waiting for on-device self test..."
for ($i = 0; $i -lt 120; $i++) {
    Start-Sleep -Seconds 1
    $Output = & $Adb shell "run-as $Package cat files/selftest_result.txt 2>/dev/null" 2>$null
    if ($LASTEXITCODE -eq 0 -and $Output) {
        $Text = ($Output -join "`n")
        Write-Host $Text
        if ($Text.StartsWith("DONE")) {
            exit 0
        }
        if ($Text.StartsWith("FAIL")) {
            exit 1
        }
    }
}

Write-Error "Timed out waiting for self-test result"
