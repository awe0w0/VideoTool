param(
    [string]$Output = "$PSScriptRoot\..\samples\sample.mp4"
)

$ErrorActionPreference = "Stop"
$Output = [System.IO.Path]::GetFullPath($Output)
New-Item -ItemType Directory -Force -Path ([System.IO.Path]::GetDirectoryName($Output)) | Out-Null

$Url = "https://www.w3schools.com/html/mov_bbb.mp4"
Write-Host "Downloading sample video..."
Invoke-WebRequest -Uri $Url -OutFile $Output
Write-Host "Saved sample video to $Output"
