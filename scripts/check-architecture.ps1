# Enforce Android module boundaries against Kotlin imports and Gradle project edges.
[CmdletBinding()]
param()
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$edges = [ordered]@{
    scene = @()
    store = @('scene')
    ai = @('scene')
    math = @('scene')
    canvas = @('scene','math')
    app = @('scene','store','ai','math','canvas')
}
$issues = [System.Collections.Generic.List[string]]::new()
$settings = [IO.File]::ReadAllText((Join-Path $root 'settings.gradle.kts'))
foreach ($module in $edges.Keys) {
    $base = Join-Path $root $module
    if (!$settings.Contains("`":$module`"")) { $issues.Add("Missing module $module") }
    $build = [IO.File]::ReadAllText((Join-Path $base 'build.gradle.kts'))
    $permitted = @($module) + $edges[$module]
    foreach ($match in [regex]::Matches($build, 'project\(\s*":([a-z]+)"\s*\)')) {
        $to = $match.Groups[1].Value
        if ($to -notin $edges[$module]) { $issues.Add("Invalid Gradle edge $module -> $to") }
    }
    $files = @(Get-ChildItem "$base/src/main/kotlin" -Recurse -File -Filter '*.kt')
    if (!$files) { $issues.Add("No production Kotlin for $module") }
    foreach ($file in $files) {
        $code = [IO.File]::ReadAllText($file.FullName)
        if ($code -notmatch "(?m)^package sgline\.$module\b") { $issues.Add("Package mismatch $module/$($file.Name)") }
        foreach ($match in [regex]::Matches($code, '(?m)^import sgline\.([a-z]+)\b')) {
            if ($match.Groups[1].Value -notin $permitted) { $issues.Add("$module/$($file.Name) imports $($match.Groups[1].Value)") }
        }
        if ($module -in @('scene','store') -and $code -match '(?m)^import android(x)?\.') { $issues.Add("Android import in $module/$($file.Name)") }
        if ($module -notin @('canvas','app') -and $code -match '(?m)^import androidx\.ink\.') { $issues.Add("Ink outside input and compositing in $module") }
    }
}
if ($issues.Count) { throw ($issues -join "`n") }
Write-Output 'Six production modules checked.'
