param(
    [string]$Root = (Split-Path -Parent $PSScriptRoot),
    [switch]$Detailed,
    [switch]$UpdateBaseline
)

$ErrorActionPreference = 'Stop'
$Root = [System.IO.Path]::GetFullPath($Root)

$skipDirsRegex = '(?i)[/\\](?:\.git|\.dart_tool|build|\.gradle|\.cxx|node_modules|dist|target|out|\.fufucode|\.claude|\.playwright-mcp|ephemeral|standalone|legacy)[/\\]'
$skipDocsRegex = '(?i)[/\\]docs[/\\](?:evidence|review-[^/\\]+)[/\\]'
$archiveRecordRegex = '(?i)^docs/archive/records/\d{4}-\d{2}/'

$pathCache = @{}
function Test-PathCached {
    param([string]$Path)
    if (-not $pathCache.ContainsKey($Path)) {
        $pathCache[$Path] = [System.IO.File]::Exists($Path) -or [System.IO.Directory]::Exists($Path)
    }
    return $pathCache[$Path]
}

function Get-RelPath {
    param([string]$FullPath)
    $rel = [System.IO.Path]::GetRelativePath($Root, $FullPath)
    return ($rel -replace '\\', '/')
}

function Strip-CodeRegions {
    param([string]$Content)
    $lines = $Content -split "`r?`n"
    $out = New-Object 'System.Collections.Generic.List[string]'
    $inFence = $false
    foreach ($line in $lines) {
        if ($line -match '^\s*(?:```|~~~)') {
            $inFence = -not $inFence
            $out.Add('')
            continue
        }
        if ($inFence) {
            $out.Add('')
            continue
        }
        $stripped = [regex]::Replace($line, '`[^`]*`', '')
        $out.Add($stripped)
    }
    return $out
}

function Resolve-MarkdownLink {
    param(
        [string]$BaseDir,
        [string]$RawTarget
    )
    $t = $RawTarget.Trim()
    if ($t.StartsWith('<') -and $t.EndsWith('>')) {
        $t = $t.Substring(1, $t.Length - 2).Trim()
    }
    if (-not $t -or $t.StartsWith('#')) { return $null }
    if ($t -match '^(?i)(?:https?|mailto|file):') { return $null }

    $hashIdx = $t.IndexOf('#')
    if ($hashIdx -ge 0) {
        $t = $t.Substring(0, $hashIdx)
    }
    $t = $t.Trim()
    if (-not $t) { return $null }

    try {
        $t = [System.Uri]::UnescapeDataString($t)
    } catch { }

    $combined = [System.IO.Path]::GetFullPath((Join-Path $BaseDir ($t -replace '/', [System.IO.Path]::DirectorySeparatorChar)))
    return $combined
}

$errors = New-Object 'System.Collections.Generic.List[pscustomobject]'
$warns  = New-Object 'System.Collections.Generic.List[pscustomobject]'

# Collect public markdown files
$publicMd = New-Object 'System.Collections.Generic.List[System.IO.FileInfo]'
foreach ($name in @('README.md', 'README.zh-CN.md', 'THIRD-PARTY-NOTICES.md')) {
    $p = Join-Path $Root $name
    if (Test-Path -LiteralPath $p) { $publicMd.Add((Get-Item -LiteralPath $p)) }
}
$publicRoots = @('scene', 'store', 'math', 'canvas', 'ai', 'app', 'tools', 'scripts', 'packages')
foreach ($sub in $publicRoots) {
    $subPath = Join-Path $Root $sub
    if (Test-Path -LiteralPath $subPath) {
        foreach ($f in (Get-ChildItem -LiteralPath $subPath -Recurse -File -Filter *.md -ErrorAction SilentlyContinue)) {
            if ($f.FullName -match $skipDirsRegex) { continue }
            $publicMd.Add($f)
        }
    }
}

$docsDir = Join-Path $Root 'docs'
$hasDocs = [System.IO.Directory]::Exists($docsDir)

$privateRootPrefixes = @('docs/', 'AGENTS.md', 'CLAUDE.md', 'GEMINI.md', 'standalone/', 'legacy/')

function Check-LinksInFile {
    param(
        [System.IO.FileInfo]$File,
        [bool]$IsPublic
    )
    $rel = Get-RelPath $File.FullName
    $baseDir = $File.DirectoryName
    $resolvedTargets = New-Object 'System.Collections.Generic.List[string]'
    $lines = Strip-CodeRegions ([System.IO.File]::ReadAllText($File.FullName))
    $lineNo = 0
    foreach ($line in $lines) {
        $lineNo++
        foreach ($m in [regex]::Matches($line, '\[[^\]]*\]\(([^)]+)\)')) {
            $raw = $m.Groups[1].Value
            $resolved = Resolve-MarkdownLink -BaseDir $baseDir -RawTarget $raw
            if (-not $resolved) { continue }

            $targetRel = Get-RelPath $resolved
            if ($IsPublic) {
                foreach ($priv in $privateRootPrefixes) {
                    if ($targetRel -eq $priv.TrimEnd('/') -or $targetRel.StartsWith($priv, [System.StringComparison]::OrdinalIgnoreCase)) {
                        $errors.Add([pscustomobject]@{
                            Check  = 'links'
                            File   = $rel
                            Line   = $lineNo
                            Detail = "Public markdown links to local-only path: $targetRel"
                        })
                    }
                }
            }

            if (-not (Test-PathCached $resolved)) {
                $errors.Add([pscustomobject]@{
                    Check  = 'links'
                    File   = $rel
                    Line   = $lineNo
                    Detail = "Broken relative link: $raw -> $targetRel"
                })
                continue
            }

            if ([System.IO.Directory]::Exists($resolved)) {
                $readme = Join-Path $resolved 'README.md'
                if ([System.IO.File]::Exists($readme)) {
                    $resolvedTargets.Add($readme)
                }
            } else {
                $resolvedTargets.Add($resolved)
            }
        }
    }
    return $resolvedTargets
}

foreach ($pf in $publicMd) {
    [void](Check-LinksInFile -File $pf -IsPublic $true)
}

if (-not $hasDocs) {
    if ($errors.Count -gt 0) {
        Write-Host "PUBLIC DOCS CHECK FAILED ($($errors.Count) error(s)):" -ForegroundColor Red
        foreach ($e in $errors) {
            Write-Host "  [$($e.Check)] $($e.File):$($e.Line) $($e.Detail)" -ForegroundColor Red
        }
        exit 1
    }
    Write-Host "docs/ absent (public clone); verified $($publicMd.Count) public markdown files, 0 errors." -ForegroundColor Green
    exit 0
}

# ---------------------------------------------------------------- Local docs/ surface checks

$docsMd = New-Object 'System.Collections.Generic.List[System.IO.FileInfo]'
foreach ($f in (Get-ChildItem -LiteralPath $docsDir -Recurse -File -Filter *.md -ErrorAction SilentlyContinue)) {
    if ($f.FullName -match $skipDirsRegex -or $f.FullName -match $skipDocsRegex) { continue }
    $docsMd.Add($f)
}

$rootAgentMd = New-Object 'System.Collections.Generic.List[System.IO.FileInfo]'
foreach ($name in @('AGENTS.md', 'CLAUDE.md', 'GEMINI.md')) {
    $p = Join-Path $Root $name
    if ([System.IO.File]::Exists($p)) { $rootAgentMd.Add((Get-Item -LiteralPath $p)) }
}

$currentDocs = New-Object 'System.Collections.Generic.List[System.IO.FileInfo]'
$archiveRecords = New-Object 'System.Collections.Generic.List[System.IO.FileInfo]'
foreach ($f in $docsMd) {
    $rel = Get-RelPath $f.FullName
    if ($rel -match $archiveRecordRegex) {
        $archiveRecords.Add($f)
    } else {
        $currentDocs.Add($f)
    }
}

$adjacency = @{}
foreach ($f in @($docsMd + $rootAgentMd)) {
    $key = [System.IO.Path]::GetFullPath($f.FullName)
    $adjacency[$key] = Check-LinksInFile -File $f -IsPublic $false
}

# Imported documents may need to remain byte-identical to an upstream archive.
# Keep their metadata outside the imported tree and bind it to the exact file.
$sourceHeaders = @{}
$sourceManifest = Join-Path $docsDir '.source-headers.json'
if ([System.IO.File]::Exists($sourceManifest)) {
    $sourceHeaders = [IO.File]::ReadAllText($sourceManifest) | ConvertFrom-Json -AsHashtable
    foreach ($rel in $sourceHeaders.Keys) {
        if ($rel -notin @($currentDocs | ForEach-Object { Get-RelPath $_.FullName })) {
            $errors.Add([pscustomobject]@{ Check='header'; File=$rel; Line=1; Detail='Source metadata has no matching document' })
        }
    }
}
foreach ($f in $currentDocs) {
    $rel = Get-RelPath $f.FullName
    if ($sourceHeaders.Contains($rel)) {
        $header = $sourceHeaders[$rel]
        $digest = (Get-FileHash -LiteralPath $f.FullName -Algorithm SHA256).Hash
        if ($header.sha256 -ne $digest -or $header.status -notmatch '^(current|proposal|historical|draft|deprecated)$' -or $header.date -notmatch '^20\d\d-\d\d-\d\d$') {
            $errors.Add([pscustomobject]@{ Check='header'; File=$rel; Line=1; Detail='Invalid source metadata or SHA-256 mismatch' })
        }
        continue
    }
    $headLines = ([System.IO.File]::ReadAllText($f.FullName) -split "`r?`n") | Select-Object -First 15
    $headText = $headLines -join "`n"
    $hasStatus = $headText -match '(?m)^status:\s*(current|proposal|historical|draft|deprecated)\b'
    $hasDate   = $headText -match '\b20\d{2}-\d{2}-\d{2}\b'
    if (-not ($hasStatus -and $hasDate)) {
        $errors.Add([pscustomobject]@{
            Check  = 'header'
            File   = $rel
            Line   = 1
            Detail = 'Missing YAML frontmatter status: and YYYY-MM-DD date:'
        })
    }
}

# Orphan BFS reachability
$entryCandidates = @(
    'AGENTS.md',
    'CLAUDE.md',
    'GEMINI.md',
    'docs/README.md',
    'docs/design/README.md',
    'docs/operations/README.md',
    'docs/FOR-HUMANS/README.md',
    'docs/FOR-HUMANS/for-me/README.md',
    'docs/FOR-HUMANS/showcase/README.md',
    'docs/HUMAN-FEEDBACK/README.md',
    'docs/archive/README.md',
    'docs/archive/records/README.md'
)
$visited = New-Object 'System.Collections.Generic.HashSet[string]' ([System.StringComparer]::OrdinalIgnoreCase)
$queue = New-Object 'System.Collections.Generic.Queue[string]'
foreach ($ec in $entryCandidates) {
    $full = [System.IO.Path]::GetFullPath((Join-Path $Root ($ec -replace '/', [System.IO.Path]::DirectorySeparatorChar)))
    if ([System.IO.File]::Exists($full) -and $visited.Add($full)) {
        $queue.Enqueue($full)
    }
}

while ($queue.Count -gt 0) {
    $cur = $queue.Dequeue()
    if (-not $adjacency.ContainsKey($cur)) { continue }
    foreach ($nxt in $adjacency[$cur]) {
        $nxtFull = [System.IO.Path]::GetFullPath($nxt)
        if (-not $nxtFull.EndsWith('.md', [System.StringComparison]::OrdinalIgnoreCase)) { continue }
        # Only traverse inside docs/ or root agent files
        $nxtRel = Get-RelPath $nxtFull
        $isInternal = $nxtRel.StartsWith('docs/', [System.StringComparison]::OrdinalIgnoreCase) -or ($nxtRel -in @('AGENTS.md', 'CLAUDE.md', 'GEMINI.md'))
        if ($isInternal -and $visited.Add($nxtFull)) {
            $queue.Enqueue($nxtFull)
        }
    }
}

foreach ($f in @($currentDocs + $archiveRecords)) {
    $full = [System.IO.Path]::GetFullPath($f.FullName)
    if (-not $visited.Contains($full)) {
        $rel = Get-RelPath $full
        $errors.Add([pscustomobject]@{
            Check  = 'orphan'
            File   = $rel
            Line   = 1
            Detail = 'Unreachable from AGENTS.md / docs/ entry points via relative links'
        })
    }
}

# Dup-name check in currentDocs (ignoring README.md)
$seenNames = @{}
foreach ($f in $currentDocs) {
    if ($f.Name -ieq 'README.md') { continue }
    $rel = Get-RelPath $f.FullName
    # Each offline worker publishes <task>/REPORT.md. Its task name identifies
    # the report. Keep global duplicate detection for other document names.
    $docName = if ($rel -match '^docs/collab/worker-outputs/([^/]+)/REPORT\.md$') {
        "$($Matches[1])-REPORT.md"
    } else { $f.Name }
    if ($seenNames.ContainsKey($docName)) {
        $errors.Add([pscustomobject]@{
            Check  = 'dup-name'
            File   = $rel
            Line   = 1
            Detail = "Duplicate document name $docName (also at $($seenNames[$docName]))"
        })
    } else {
        $seenNames[$docName] = $rel
    }
}

# Banned pattern check on currentDocs + publicMd (no raw private literals stored in this public script)
$bannedRegexes = @(
    @{ Name = 'windows-user-path'; Pattern = '(?i)[A-Z]:\\Users\\[A-Za-z0-9._-]+\\' },
    @{ Name = 'personal-email';    Pattern = '(?i)[A-Za-z0-9._%+-]+@(?:qq|163|126)\.com\b' }
)
foreach ($f in @($currentDocs + $publicMd)) {
    $rel = Get-RelPath $f.FullName
    $lineNo = 0
    foreach ($line in ([System.IO.File]::ReadAllText($f.FullName) -split "`r?`n")) {
        $lineNo++
        foreach ($br in $bannedRegexes) {
            if ($line -match $br.Pattern) {
                $errors.Add([pscustomobject]@{
                    Check  = 'banned'
                    File   = $rel
                    Line   = $lineNo
                    Detail = "Matches banned pattern ($($br.Name))"
                })
            }
        }
    }
}

# Code reference check: public code/scripts must not link into missing or top-level private docs/
$codeRoots = $publicRoots |
    ForEach-Object { Join-Path $Root ($_ -replace '/', [System.IO.Path]::DirectorySeparatorChar) } |
    Where-Object { [System.IO.Directory]::Exists($_) }

foreach ($dir in $codeRoots) {
    $codeFiles = Get-ChildItem -LiteralPath $dir -Recurse -File -Include *.kt, *.kts, *.rs, *.js, *.cjs, *.mjs, *.c, *.cpp, *.md, *.ps1, *.py, *.cmd, *.sh -ErrorAction SilentlyContinue
    foreach ($f in $codeFiles) {
        if ($f.FullName -match $skipDirsRegex) { continue }
        if ($f.Name -in @('check-docs.ps1', 'privacy-guard.ps1')) { continue }
        $rel = Get-RelPath $f.FullName
        $lineNo = 0
        foreach ($line in ([System.IO.File]::ReadAllText($f.FullName) -split "`r?`n")) {
            $lineNo++
            foreach ($m in [regex]::Matches($line, 'docs/[A-Za-z0-9_\-./]+\.md')) {
                $idx = $m.Index
                if ($idx -gt 0 -and $line[$idx - 1] -match '[A-Za-z0-9_\-/\\.]') { continue }
                $ref = $m.Value
                $errors.Add([pscustomobject]@{
                    Check  = 'coderef'
                    File   = $rel
                    Line   = $lineNo
                    Detail = "Public code/script references private root $ref"
                })
            }
        }
    }
}

# Baseline comparison (FuFuCode parity)
$baselinePath = Join-Path $docsDir '.docs-check-baseline.json'
$baseline = $null
if ([System.IO.File]::Exists($baselinePath)) {
    $baseline = Get-Content -Raw -LiteralPath $baselinePath | ConvertFrom-Json
}

function Get-Key { param($Item) return "$($Item.Check)|$($Item.File)|$($Item.Line)|$($Item.Detail)" }

$baselineErrorKeys = New-Object 'System.Collections.Generic.HashSet[string]'
$baselineWarnKeys  = New-Object 'System.Collections.Generic.HashSet[string]'
$currentErrorKeys  = New-Object 'System.Collections.Generic.HashSet[string]'
if ($baseline) {
    foreach ($e in $baseline.errors) { [void]$baselineErrorKeys.Add((Get-Key $e)) }
    foreach ($w in $baseline.warns)  { [void]$baselineWarnKeys.Add((Get-Key $w)) }
}
foreach ($e in $errors) { [void]$currentErrorKeys.Add((Get-Key $e)) }

$newErrors = @($errors | Where-Object { -not $baselineErrorKeys.Contains((Get-Key $_)) })
$newWarns  = @($warns  | Where-Object { -not $baselineWarnKeys.Contains((Get-Key $_)) })
$fixedCount = 0
foreach ($k in $baselineErrorKeys) { if (-not $currentErrorKeys.Contains($k)) { $fixedCount++ } }

if ($UpdateBaseline) {
    $payload = [ordered]@{
        updated = (Get-Date).ToString('yyyy-MM-dd HH:mm:ss')
        note    = 'Docs check baseline; only allowed to shrink.'
        errors  = @($errors | ForEach-Object { [ordered]@{ Check=$_.Check; File=$_.File; Line=$_.Line; Detail=$_.Detail } })
        warns   = @($warns  | ForEach-Object { [ordered]@{ Check=$_.Check; File=$_.File; Line=$_.Line; Detail=$_.Detail } })
    }
    ($payload | ConvertTo-Json -Depth 5) | Set-Content -LiteralPath $baselinePath -Encoding utf8
    Write-Host ("Baseline written to docs/.docs-check-baseline.json : errors={0} warns={1}" -f $errors.Count, $warns.Count) -ForegroundColor Yellow
    exit 0
}

$totalMd = $docsMd.Count + $publicMd.Count + $rootAgentMd.Count
Write-Host ''
Write-Host "docs check  root=$Root" -ForegroundColor Cyan
Write-Host ("  markdown files: {0} (docs/: {1}, public/root: {2})" -f $totalMd, $docsMd.Count, ($publicMd.Count + $rootAgentMd.Count))

foreach ($c in @('links', 'header', 'orphan', 'dup-name', 'banned', 'coderef')) {
    $items = @($errors | Where-Object Check -eq $c)
    $new = @($items | Where-Object { -not $baselineErrorKeys.Contains((Get-Key $_)) })
    $color = if ($new.Count -gt 0) { 'Red' } elseif ($items.Count -gt 0) { 'DarkYellow' } else { 'Green' }
    Write-Host ("  {0,-9} error {1,4}   new {2,3}" -f $c, $items.Count, $new.Count) -ForegroundColor $color
}

if ($warns.Count -gt 0) {
    $color = if ($newWarns.Count -gt 0) { 'Yellow' } else { 'DarkGray' }
    Write-Host ("  warn {0} (new {1})" -f $warns.Count, $newWarns.Count) -ForegroundColor $color
}
if ($fixedCount -gt 0) {
    Write-Host ("  fixed {0} compared to baseline" -f $fixedCount) -ForegroundColor Green
}

$toShow = if ($Detailed) { $errors } else { $newErrors }
foreach ($e in ($toShow | Select-Object -First 60)) {
    $isNew = -not $baselineErrorKeys.Contains((Get-Key $e))
    Write-Host ("    [{0}] {1}:{2} {3}" -f $e.Check, $e.File, $e.Line, $e.Detail) -ForegroundColor $(if ($isNew) { 'Red' } else { 'DarkYellow' })
}
$warnToShow = if ($Detailed) { $warns } else { $newWarns }
foreach ($w in ($warnToShow | Select-Object -First 40)) {
    Write-Host ("    (warn) [{0}] {1}:{2} {3}" -f $w.Check, $w.File, $w.Line, $w.Detail) -ForegroundColor DarkGray
}

Write-Host ''
if ($newErrors.Count -gt 0) {
    Write-Host ("FAILED: {0} new error(s) (baseline {1})" -f $newErrors.Count, ($errors.Count - $newErrors.Count)) -ForegroundColor Red
    exit 1
}
Write-Host "DOCS GUARD OK: $($currentDocs.Count) current docs verified, $($archiveRecords.Count) archive records reachable, 0 errors." -ForegroundColor Green
