param(
    [string]$Root = (Split-Path -Parent (Split-Path -Parent $PSScriptRoot))
)

$ErrorActionPreference = 'Stop'
$Root = [System.IO.Path]::GetFullPath($Root)

if (-not (Test-Path -LiteralPath (Join-Path $Root '.git'))) {
    Write-Error "Not a git repository: $Root"
    exit 1
}

$findings = New-Object 'System.Collections.Generic.List[string]'

$protectedPathRegex = '(?i:^(?:docs|standalone|legacy|AGENTS\.md|CLAUDE\.md|GEMINI\.md|\.claude|\.fufucode|\.playwright-mcp)(?:/|$)|(?:^|/)\.env(?:\.|$)|(?:^|/)[^/]*\.local(?:\.|/|$)|(?:^|/)(?:secrets|credentials[^/]*\.json)(?:/|$)|\.(?:pem|p12|pfx|key|snk|keystore|jks)$)'

function Invoke-GitLines {
    param([string[]]$GitArgs)
    $out = & git -C $Root @GitArgs 2>$null
    if ($LASTEXITCODE -ne 0) { return @() }
    return @($out | Where-Object { $_ -and $_.Trim() -ne '' })
}

# 1. Tracked and staged files
$trackedFiles = Invoke-GitLines @('ls-files')
$stagedFiles  = Invoke-GitLines @('diff', '--cached', '--name-only', '--diff-filter=ACMRT')

foreach ($f in ($trackedFiles + $stagedFiles | Select-Object -Unique)) {
    $norm = $f -replace '\\', '/'
    if ($norm -match $protectedPathRegex) {
        $findings.Add("[protected-path] Tracked or staged private/excluded file: $norm")
    }
}

# 2. Commit history reachable from HEAD (must stay 100% clean)
$hasHead = $false
& git -C $Root rev-parse --verify HEAD 2>$null | Out-Null
if ($LASTEXITCODE -eq 0) {
    $hasHead = $true
}

if ($hasHead) {
    $historyFiles = Invoke-GitLines @('log', 'HEAD', '--name-only', '--pretty=format:')
    foreach ($f in ($historyFiles | Select-Object -Unique)) {
        $norm = $f -replace '\\', '/'
        if ($norm -match $protectedPathRegex) {
            $findings.Add("[history-path] Protected path present in HEAD commit history: $norm")
        }
    }

    $authors = Invoke-GitLines @('log', 'HEAD', '--format=%H%x09%an%x09%ae%x09%cn%x09%ce')
    foreach ($line in $authors) {
        $parts = $line -split "`t"
        if ($parts.Count -lt 5) { continue }
        $sha = $parts[0].Substring(0, 7)
        $ae  = $parts[2]
        $ce  = $parts[4]
        foreach ($mail in @($ae, $ce)) {
            if ($mail -match '(?i)@(?:qq|163|126|gmail|outlook|hotmail)\.com$') {
                $findings.Add("[commit-email] Commit $sha uses personal email address: $mail (expected GitHub noreply)")
            }
        }
    }
}

# 3. Content scan of tracked files
$binaryExts = [System.Collections.Generic.HashSet[string]]::new([System.StringComparer]::OrdinalIgnoreCase)
foreach ($ext in @('.png','.jpg','.jpeg','.webp','.gif','.ico','.ttf','.otf','.woff','.woff2','.dll','.so','.dylib','.apk','.aab','.jar','.class','.dex','.pdf','.zip','.tar','.gz','.bin','.obj','.exp','.lib','.Z')) {
    [void]$binaryExts.Add($ext)
}

$contentRules = @(
    @{ Name = 'windows-user-path'; Pattern = '(?i)[A-Za-z]:\\Users\\[A-Za-z0-9._-]+\\' },
    @{ Name = 'unix-home-path';    Pattern = '(?:/Users|/home)/[A-Za-z0-9._-]+/' },
    @{ Name = 'personal-email';    Pattern = '(?i)[A-Za-z0-9._%+-]+@(?:qq|163|126)\.com\b' },
    @{ Name = 'adb-device-serial'; Pattern = '(?:\badb\s+-s\s+[A-Za-z0-9_-]{8,}|\bR52[A-Z0-9]{8}\b)' },
    @{ Name = 'private-key';       Pattern = '-----BEGIN [A-Z ]*PRIVATE KEY-----' },
    @{ Name = 'api-token';         Pattern = '(?:ghp_[A-Za-z0-9]{20,}|github_pat_[A-Za-z0-9_]{20,}|sk-[A-Za-z0-9]{20,}|AIza[0-9A-Za-z_-]{35})' },
    @{ Name = 'loopback-port';     Pattern = 'https?://(?:127\.0\.0\.1|localhost):(?!(?:8080|11434)\b)\d{4,5}' }
)

foreach ($rel in $trackedFiles) {
    $norm = $rel -replace '\\', '/'
    if ($norm -eq 'scripts/ci/privacy-guard.ps1') { continue }
    $full = Join-Path $Root ($norm -replace '/', [System.IO.Path]::DirectorySeparatorChar)
    if (-not [System.IO.File]::Exists($full)) { continue }
    $ext = [System.IO.Path]::GetExtension($full)
    if ($binaryExts.Contains($ext)) { continue }

    $lineNo = 0
    $text = [System.IO.File]::ReadAllText($full)
    foreach ($line in ($text -split "`r?`n")) {
        $lineNo++
        foreach ($rule in $contentRules) {
            if ($line -match $rule.Pattern) {
                $findings.Add("[content/$($rule.Name)] $norm`:$lineNo matches sensitive pattern")
            }
        }
        if ($ext -ieq '.md' -and $line -match '\[[^\]]*\]\(([^)]+)\)') {
            $baseDir = Split-Path -Parent $full
            foreach ($m in [regex]::Matches($line, '\[[^\]]*\]\(([^)]+)\)')) {
                $target = $m.Groups[1].Value.Trim()
                if ($target -match '^(?i)(?:https?|mailto|#)') { continue }
                $cleanTarget = ($target -split '#')[0].Trim()
                if (-not $cleanTarget) { continue }
                $resolvedTarget = [System.IO.Path]::GetFullPath((Join-Path $baseDir ($cleanTarget -replace '/', [System.IO.Path]::DirectorySeparatorChar)))
                $targetRel = ([System.IO.Path]::GetRelativePath($Root, $resolvedTarget) -replace '\\', '/')
                if ($targetRel -match '(?i)^(?:docs|standalone|legacy|AGENTS\.md|CLAUDE\.md|GEMINI\.md)(?:/|$)') {
                    $findings.Add("[public-link] $norm`:$lineNo links to local-only path '$targetRel'")
                }
            }
        }
    }
}

if ($findings.Count -gt 0) {
    Write-Host "PRIVACY GUARD FAILED ($($findings.Count) finding(s)):" -ForegroundColor Red
    foreach ($f in $findings) {
        Write-Host "  - $f" -ForegroundColor Red
    }
    exit 1
}

$commitCount = if ($hasHead) { @(Invoke-GitLines @('rev-list', '--count', 'HEAD'))[0] } else { '0' }
Write-Host "PRIVACY GUARD OK: $($trackedFiles.Count) tracked files and $commitCount HEAD commit(s) clean." -ForegroundColor Green
