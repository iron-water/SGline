param(
    [Parameter(Mandatory)][string]$Avd,
    [string]$Output = 'out/emulator',
    [ValidateSet('native','paper','complete','stress','app','formula','all')][string]$Mode = 'complete',
    [int]$Port = 5582,
    [ValidateRange(30,1200)][int]$BootTimeoutSeconds = 480
)
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot/android-env.ps1"
$serial = "emulator-$Port"
New-Item -ItemType Directory -Path $Output -Force | Out-Null
# Own the lifetime of the ADB server so its pipes cannot keep the outer runner open.
$adbPort = $Port + 1000
$env:ANDROID_ADB_SERVER_PORT = [string]$adbPort
$probe = [Net.Sockets.TcpListener]::new([Net.IPAddress]::Loopback,$adbPort)
try { $probe.Start() } finally { $probe.Stop() }
$server = Start-Process adb -ArgumentList '-P',$adbPort,'nodaemon','server' -RedirectStandardOutput "$Output/adb.log" -RedirectStandardError "$Output/adb.err" -NoNewWindow -PassThru
try {
Start-Sleep -Seconds 2
if ($server.HasExited) { throw 'Private ADB server failed to start' }
if ((adb devices) -match "^$serial\s") { throw 'Selected emulator port is already in use' }
$exe = Join-Path $env:ANDROID_HOME 'emulator/emulator.exe'
$apk = 'app/build/android/outputs/apk/debug/app-debug.apk'
$report = [ordered]@{ formulaEvidence=1; mode=$Mode; apk=(Get-FileHash $apk).Hash; stages=[ordered]@{}; finished=$false; passed=$false }
function Save-EmulatorReport {
    $report | ConvertTo-Json -Depth 6 | Set-Content -Encoding utf8 "$Output/result.json"
}
# Use an ephemeral disk overlay. Window geometry and Bluetooth changes never reach the original AVD.
$avdProcess = Start-Process -FilePath $exe -ArgumentList '-avd',$Avd,'-port',$Port,'-read-only','-no-window','-no-snapshot','-no-audio','-no-boot-anim','-gpu','swiftshader','-memory','3072' -RedirectStandardOutput "$Output/boot.log" -RedirectStandardError "$Output/boot.err" -PassThru
try {
    Save-EmulatorReport
    $boot = [Diagnostics.Stopwatch]::StartNew()
    $alias = "127.0.0.1:$($Port + 1)"
    $nextLog = 0
    do {
        Start-Sleep -Seconds 3
        if ($avdProcess.HasExited) { Get-Content "$Output/boot.log" -Tail 6; throw 'Emulator stopped during boot' }
        $devices = @(adb devices)
        # The emulator can appear on both transports. Prefer an online transport on each poll.
        if ($devices -match "^emulator-$Port\s+device\b") {
            $serial = "emulator-$Port"
        } elseif ($devices -match "^$([regex]::Escape($alias))\s+device\b") {
            $serial = $alias
        } elseif ($boot.Elapsed.TotalSeconds -ge 15) {
            adb connect $alias 2>$null | Out-Null
        }
        $ready = adb -s $serial shell getprop sys.boot_completed 2>$null
        if ($boot.Elapsed.TotalSeconds -ge $nextLog -or $ready -eq '1') {
            $nextLog += 30
            Write-Output ("AVD boot {0}s, sys.boot_completed={1}" -f [int]$boot.Elapsed.TotalSeconds,$ready)
        }
    } until ($ready -eq '1' -or $boot.Elapsed.TotalSeconds -ge $BootTimeoutSeconds)
    $report.bootSeconds = [int]$boot.Elapsed.TotalSeconds
    if ($ready -ne '1') { throw "Emulator did not boot in $BootTimeoutSeconds seconds" }
    adb -s $serial shell svc bluetooth disable
    Start-Sleep -Seconds 8
    adb -s $serial shell input keyevent KEYCODE_WAKEUP
    adb -s $serial shell wm dismiss-keyguard
    $report.api = (adb -s $serial shell getprop ro.build.version.sdk).Trim()
    $report.abi = (adb -s $serial shell getprop ro.product.cpu.abi).Trim()
    $modules = @()
    if ($Mode -in 'native','all') { $modules += 'ai','math','canvas' }
    if ($Mode -in 'app','all') { $modules += 'app' }
    if ($Mode -eq 'formula') { $modules += 'math','app' }
    foreach ($module in $modules) {
        $build = "$module/build"
        if ($module -eq 'app') {
            $build = 'app/build/android'
            adb -s $serial install -r -t $apk
            if ($LASTEXITCODE) { throw 'App install failed' }
        }
        $path = "$build/outputs/apk/androidTest/debug/$module-debug-androidTest.apk"
        if (!(Test-Path $path)) { throw "Build $path before running native tests" }
        adb -s $serial install -r -t $path
        if ($LASTEXITCODE) { throw "Install failed for $module" }
        $filterArgs = @()
        if ($Mode -eq 'formula' -and $module -eq 'app') {
            $filterArgs = @('-e','class','sgline.app.DocumentTest#scaledFormulaDenominatorSurvivesSnapshotAndOfflineCircle')
        }
        $result = adb -s $serial shell am instrument -w @filterArgs "sgline.$module.test/androidx.test.runner.AndroidJUnitRunner"
        $exit = $LASTEXITCODE
        $result | Set-Content "$Output/$module.txt"
        $result | Select-Object -Last 9
        $report.stages[$module] = $exit -eq 0 -and [bool]($result -match '^OK \([1-9]\d* tests?\)') -and !($result -match 'FAILURES!!!|INSTRUMENTATION_FAILED|Process crashed')
        Save-EmulatorReport
        if ($module -in 'math','app') {
            # The render tests write only generated samples into the test sandbox.
            $package = if ($module -eq 'math') { 'sgline.math.test' } else { 'sgline.app' }
            $files = if ($module -eq 'math') { 'files/formula-sheet.png','files/formula-timing.tsv' } else { 'cache/formula-circle.png' }
            foreach ($sample in $files) {
                $dest = Join-Path $Output ([IO.Path]::GetFileName($sample))
                $process = [Diagnostics.Process]::new()
                $process.StartInfo.FileName = 'adb'
                $process.StartInfo.UseShellExecute = $false
                $process.StartInfo.RedirectStandardOutput = $true
                foreach ($arg in @('-s',$serial,'exec-out','run-as',$package,'cat',$sample)) { $process.StartInfo.ArgumentList.Add($arg) }
                $file = [IO.File]::Create($dest)
                try {
                    [void]$process.Start()
                    $process.StandardOutput.BaseStream.CopyTo($file)
                    $process.WaitForExit()
                    if ($process.ExitCode -ne 0 -or $file.Length -eq 0) { $report.stages[$module] = $false }
                } finally { $file.Dispose(); $process.Dispose() }
                if ($sample.EndsWith('.png')) {
                    $bytes = [IO.File]::ReadAllBytes($dest)
                    if ($bytes.Length -lt 8 -or [BitConverter]::ToString($bytes,0,8) -ne '89-50-4E-47-0D-0A-1A-0A') {
                        $report.stages[$module] = $false
                    }
                } elseif (@(Get-Content -LiteralPath $dest -Encoding utf8).Count -ne 3) {
                    $report.stages[$module] = $false
                }
            }
        }
    }
    $flows = @()
    if ($Mode -in 'complete','paper','stress') { $flows += $Mode }
    if ($Mode -eq 'all') { $flows += 'complete','stress' }
    foreach ($flow in $flows) {
        $destination = if ($Mode -eq 'all') { "$Output/$flow" } else { $Output }
        python -u "$PSScriptRoot/emulator_flow.py" --serial $serial --out $destination --mode $flow
        $report.stages[$flow] = $LASTEXITCODE -eq 0
        Save-EmulatorReport
    }
    $report.passed = $report.stages.Count -gt 0 -and !($report.stages.Values -contains $false)
    if (!$report.passed) { throw 'Inspect failed stages in result.json' }
} finally {
    Save-EmulatorReport
    if (!$avdProcess.HasExited) {
        $capture = Start-Process adb -ArgumentList '-s',$serial,'logcat','-d','-b','crash','-t','120' -RedirectStandardOutput "$Output/crash.log" -NoNewWindow -PassThru
        if (!$capture.WaitForExit(8000)) { $capture.Kill() }
        $stop = Start-Process adb -ArgumentList '-s',$serial,'emu','kill' -NoNewWindow -PassThru
        if (!$stop.WaitForExit(8000)) { $stop.Kill() }
        if (!$avdProcess.WaitForExit(20000)) { $avdProcess.Kill($true) }
    }
    $report.finished = $true
    Save-EmulatorReport
}
} finally {
    if (!$server.HasExited) { $server.Kill($true); $server.WaitForExit() }
}
