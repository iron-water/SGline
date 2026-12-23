# Enforce Android module boundaries and audit app subpackage cycles, dead Gradle deps, and scattered palettes.
[CmdletBinding()]
param(
    [switch]$StrictApp
)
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
$appWarnings = [System.Collections.Generic.List[string]]::new()
$settings = [IO.File]::ReadAllText((Join-Path $root 'settings.gradle.kts'))

foreach ($module in $edges.Keys) {
    $base = Join-Path $root $module
    if (!$settings.Contains("`":$module`"")) { $issues.Add("Missing module $module") }
    $build = [IO.File]::ReadAllText((Join-Path $base 'build.gradle.kts'))
    $permitted = @($module) + $edges[$module]
    $declaredProjectDeps = [System.Collections.Generic.List[string]]::new()
    foreach ($match in [regex]::Matches($build, 'project\(\s*":([a-z]+)"\s*\)')) {
        $to = $match.Groups[1].Value
        $declaredProjectDeps.Add($to)
        if ($to -notin $edges[$module]) { $issues.Add("Invalid Gradle edge $module -> $to") }
    }
    $files = @(Get-ChildItem "$base/src/main/kotlin" -Recurse -File -Filter '*.kt')
    if (!$files) { $issues.Add("No production Kotlin for $module") }
    $usedProjectDeps = [System.Collections.Generic.HashSet[string]]::new()
    foreach ($file in $files) {
        $code = [IO.File]::ReadAllText($file.FullName)
        $relative = [IO.Path]::GetRelativePath("$base/src/main/kotlin", $file.FullName).Replace('\','/')
        $expected = "sgline\.$module\b"
        if ($module -eq 'math' -and $relative -cmatch '^com/hrm/latex/(base|parser|renderer)/') {
            $package = $relative.Substring(0, $relative.LastIndexOf('/')).Replace('/','.')
            $expected = [Regex]::Escape($package) + '\s*$'
        }
        if ($code -cnotmatch "(?m)^package $expected") { $issues.Add("Package mismatch $module/$relative") }
        if ($module -ne 'math' -and $code -match '(?m)^import com\.hrm\.latex\.') {
            $issues.Add("$module/$relative uses the formula implementation directly")
        }
        foreach ($match in [regex]::Matches($code, '(?m)^import sgline\.([a-z]+)\b')) {
            $dep = $match.Groups[1].Value
            if ($dep -notin $permitted) { $issues.Add("$module/$($file.Name) imports $($dep)") }
            if ($dep -ne $module) { [void]$usedProjectDeps.Add($dep) }
        }
        if ($module -in @('scene','store') -and $code -match '(?m)^import android(x)?\.') { $issues.Add("Android import in $module/$($file.Name)") }
        if ($module -notin @('canvas','app') -and $code -match '(?m)^import androidx\.ink\.') { $issues.Add("Ink outside input and compositing in $module") }
    }
    foreach ($dep in ($declaredProjectDeps | Select-Object -Unique)) {
        if (-not $usedProjectDeps.Contains($dep)) {
            $appWarnings.Add("Unused Gradle project dependency: $module -> :$dep")
        }
    }
    # Check unused direct external deps commonly flagged in audits
    if ($build -match 'material3' -and $module -eq 'canvas') {
        $hasM3 = $false
        foreach ($f in $files) {
            if ([IO.File]::ReadAllText($f.FullName) -match 'androidx\.compose\.material3\.') { $hasM3 = $true; break }
        }
        if (-not $hasM3) { $appWarnings.Add("Unused dependency: canvas -> compose.material3") }
    }
    if ($build -match 'material-icons-core') {
        $hasIcons = $false
        foreach ($f in $files) {
            if ([IO.File]::ReadAllText($f.FullName) -match 'androidx\.compose\.material\.icons\.') { $hasIcons = $true; break }
        }
        if (-not $hasIcons) { $appWarnings.Add("Unused dependency: $module -> material-icons-core") }
    }
    if ($build -match 'kotlinx-coroutines-android') {
        $hasCoro = $false
        foreach ($f in $files) {
            if ([IO.File]::ReadAllText($f.FullName) -match 'kotlinx\.coroutines\.') { $hasCoro = $true; break }
        }
        if (-not $hasCoro) { $appWarnings.Add("Unused dependency: $module -> kotlinx-coroutines-android") }
    }
}

# App subpackage dependency cycle audit (e.g., <root> <-> sync)
$appSrc = Join-Path $root 'app/src/main/kotlin/sgline/app'
if (Test-Path $appSrc) {
    $pkgGraph = @{}
    $hexOutsideDesign = [System.Collections.Generic.List[string]]::new()
    foreach ($file in (Get-ChildItem $appSrc -Recurse -File -Filter '*.kt')) {
        $rel = [IO.Path]::GetRelativePath($appSrc, $file.FullName).Replace('\','/')
        $pkg = if ($rel.Contains('/')) { $rel.Substring(0, $rel.IndexOf('/')) } else { '<root>' }
        if (-not $pkgGraph.ContainsKey($pkg)) { $pkgGraph[$pkg] = [System.Collections.Generic.HashSet[string]]::new() }
        $code = [IO.File]::ReadAllText($file.FullName)
        foreach ($m in [regex]::Matches($code, '(?m)^import sgline\.app\.([a-z0-9_]+)\.')) {
            $target = $m.Groups[1].Value
            if ($target -ne $pkg) { [void]$pkgGraph[$pkg].Add($target) }
        }
        if ([regex]::IsMatch($code, '(?m)^import sgline\.app\.[A-Z]')) {
            if ($pkg -ne '<root>') { [void]$pkgGraph[$pkg].Add('<root>') }
        }
        if ($pkg -ne 'design' -and $pkg -ne 'courses' -and [regex]::IsMatch($code, 'Color\(\s*0x[0-9A-Fa-f]{6,8}\s*\)')) {
            $count = ([regex]::Matches($code, 'Color\(\s*0x[0-9A-Fa-f]{6,8}\s*\)')).Count
            $hexOutsideDesign.Add("$rel ($count)")
        }
    }
    $cycles = [System.Collections.Generic.HashSet[string]]::new()
    foreach ($a in $pkgGraph.Keys) {
        foreach ($b in $pkgGraph[$a]) {
            if ($pkgGraph.ContainsKey($b) -and $pkgGraph[$b].Contains($a)) {
                $pair = (@($a, $b) | Sort-Object) -join ' <-> '
                [void]$cycles.Add($pair)
            }
        }
    }
    foreach ($c in ($cycles | Sort-Object)) {
        $appWarnings.Add("App subpackage cycle: $c")
    }
    if ($hexOutsideDesign.Count -gt 0) {
        $appWarnings.Add("Hardcoded Color(0x...) outside design/ ($($hexOutsideDesign.Count) files): $($hexOutsideDesign -join ', ')")
    }
}

if ($issues.Count) { throw ($issues -join "`n") }
Write-Output 'Six production modules checked.'
if ($appWarnings.Count -gt 0) {
    foreach ($w in $appWarnings) { Write-Output "AUDIT: $w" }
    if ($StrictApp) {
        throw ("StrictApp architecture audit failed ($($appWarnings.Count) issue(s)).")
    }
} else {
    Write-Output 'App architecture audit clean.'
}
