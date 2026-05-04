$ErrorActionPreference = "Stop"
$BundledPython = "$env:USERPROFILE\.cache\codex-runtimes\codex-primary-runtime\dependencies\python\python.exe"
if (Test-Path $BundledPython) {
    & $BundledPython "$PSScriptRoot\app.py"
} else {
    python "$PSScriptRoot\app.py"
}
