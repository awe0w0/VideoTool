$ErrorActionPreference = "Stop"
$BundledPython = "$env:USERPROFILE\.cache\codex-runtimes\codex-primary-runtime\dependencies\python\python.exe"
if (Test-Path $BundledPython) {
    & $BundledPython "$PSScriptRoot\videotool_cli.py" @args
} else {
    python "$PSScriptRoot\videotool_cli.py" @args
}
exit $LASTEXITCODE
