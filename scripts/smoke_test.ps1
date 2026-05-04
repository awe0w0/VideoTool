$ErrorActionPreference = "Stop"
$BundledPython = "$env:USERPROFILE\.cache\codex-runtimes\codex-primary-runtime\dependencies\python\python.exe"
if (Test-Path $BundledPython) {
    & $BundledPython "$PSScriptRoot\..\tests\smoke_test.py"
} else {
    python "$PSScriptRoot\..\tests\smoke_test.py"
}
exit $LASTEXITCODE
