# Requires a populated Gradle and Cargo cache. Instrumentation is a separate, explicit mode.
[CmdletBinding()]
param([string]$Avd = '', [string]$Output = 'out/verification')
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot/android-env.ps1"
function Invoke-VerifiedCommand {
    param([string]$Program, [string[]]$Arguments)
    & $Program @Arguments
    if ($LASTEXITCODE -ne 0) { throw "$Program exited with $LASTEXITCODE" }
}
Push-Location (Split-Path -Parent $PSScriptRoot)
try {
    & "$PSScriptRoot/check-architecture.ps1"
    Invoke-VerifiedCommand python @('-m','unittest','discover','-s','tools/sgp/tests')
    Invoke-VerifiedCommand python @('tools/checks/run.py','selftest')
    foreach ($test in @('ai/src/test/js/harness.test.cjs','tools/starry/test.js','tools/mcp/test/run.js','tools/obsidian/test/run.js','tools/obsidian/scripts/check.mjs','tools/obsidian/scripts/build.mjs','tools/obsidian/scripts/smoke.mjs','tools/obsidian/scripts/simulate-10-pages.mjs')) {
        Invoke-VerifiedCommand node @($test)
    }
    $env:CARGO_NET_OFFLINE = 'true'
    Invoke-VerifiedCommand cargo @('test','--manifest-path','math/native/Cargo.toml','--workspace','--locked','--offline','-j','2')
    $gradle = if ($IsWindows) { './gradlew.bat' } else { './gradlew' }
    $targets = @(':scene:test',':store:test',':ai:testDebugUnitTest',':canvas:testDebugUnitTest',':math:testDebugUnitTest',':app:testDebugUnitTest',':app:assembleDebug',':app:assembleDebugAndroidTest',':ai:assembleDebugAndroidTest',':math:assembleDebugAndroidTest',':canvas:assembleDebugAndroidTest')
    Invoke-VerifiedCommand $gradle (@('--offline','--no-daemon','--console=plain','--no-watch-fs','--max-workers=2') + $targets)
    if ($Avd) {
        & "$PSScriptRoot/emulator.ps1" -Avd $Avd -Mode all -Output $Output
        Invoke-VerifiedCommand python @('scripts/verify-run.py',$Output)
    } else { Write-Output 'Host checks complete. Device tests were built but not run.' }
} finally { Pop-Location }
