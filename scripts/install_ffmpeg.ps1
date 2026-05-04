param(
    [string]$Destination = "$PSScriptRoot\..\tools\ffmpeg"
)

$ErrorActionPreference = "Stop"
$Destination = [System.IO.Path]::GetFullPath($Destination)
$Ffmpeg = Join-Path $Destination "bin\ffmpeg.exe"
$Ffprobe = Join-Path $Destination "bin\ffprobe.exe"

if ((Test-Path $Ffmpeg) -and (Test-Path $Ffprobe)) {
    Write-Host "FFmpeg already installed: $Destination"
    exit 0
}

$Url = "https://www.gyan.dev/ffmpeg/builds/ffmpeg-release-essentials.zip"
$TempRoot = Join-Path ([System.IO.Path]::GetTempPath()) ("videotool_ffmpeg_" + [System.Guid]::NewGuid().ToString("N"))
$Zip = Join-Path $TempRoot "ffmpeg.zip"
$Extract = Join-Path $TempRoot "extract"
New-Item -ItemType Directory -Force -Path $TempRoot, $Extract | Out-Null

Write-Host "Downloading FFmpeg..."
Invoke-WebRequest -Uri $Url -OutFile $Zip
Write-Host "Extracting FFmpeg..."
Expand-Archive -Path $Zip -DestinationPath $Extract -Force

$Bin = Get-ChildItem -Path $Extract -Recurse -Filter "ffmpeg.exe" | Select-Object -First 1 | ForEach-Object { $_.Directory.FullName }
if (-not $Bin) {
    throw "ffmpeg.exe not found in downloaded archive"
}

New-Item -ItemType Directory -Force -Path (Join-Path $Destination "bin") | Out-Null
Copy-Item -Force (Join-Path $Bin "ffmpeg.exe") (Join-Path $Destination "bin\ffmpeg.exe")
Copy-Item -Force (Join-Path $Bin "ffprobe.exe") (Join-Path $Destination "bin\ffprobe.exe")
Copy-Item -Force (Join-Path $Bin "ffplay.exe") (Join-Path $Destination "bin\ffplay.exe") -ErrorAction SilentlyContinue

Remove-Item -Recurse -Force $TempRoot
Write-Host "Installed FFmpeg to $Destination"
