<#
.SYNOPSIS
    SGline 一键离线验证脚本（对标 FuFuCode：代码/架构/测试回归独立于人工文档巡检）。

.PARAMETER SkipAnalyze
    跳过 flutter analyze（快速迭代时使用；最终验收勿跳过）。

.PARAMETER SkipFlutterTest
    跳过 flutter test（仅跑架构守卫 + analyze）。

.PARAMETER BuildHostSandbox
    先尝试用 app\tool\build_js_sandbox_host.cmd 编译 sg_js.dll，再运行全部单测。
#>
[CmdletBinding()]
param(
    [switch]$SkipAnalyze,
    [switch]$SkipFlutterTest,
    [switch]$BuildHostSandbox
)

$ErrorActionPreference = 'Stop'
$root = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$flutter = if (Test-Path 'C:\dev\flutter\bin\flutter.bat') { 'C:\dev\flutter\bin\flutter.bat' } else { 'flutter' }

if (-not $env:PUB_HOSTED_URL) { $env:PUB_HOSTED_URL = 'https://pub.flutter-io.cn' }
if (-not $env:FLUTTER_STORAGE_BASE_URL) { $env:FLUTTER_STORAGE_BASE_URL = 'https://storage.flutter-io.cn' }

function Invoke-Step {
    param([string]$Title, [scriptblock]$Body)
    Write-Host "`n=== $Title ===" -ForegroundColor Cyan
    & $Body
    if ($LASTEXITCODE -ne 0) {
        throw "Step failed ($LASTEXITCODE): $Title"
    }
}

if ($BuildHostSandbox) {
    Invoke-Step 'Build host QuickJS sandbox (sg_js.dll)' {
        cmd /c (Join-Path $root 'app\tool\build_js_sandbox_host.cmd')
    }
}

Invoke-Step 'Architecture guard (MIT Axiomatic Design lower-triangle)' {
    pwsh -NoProfile -File (Join-Path $root 'scripts\check-architecture.ps1') -Root $root
}

if (-not $SkipAnalyze) {
    Invoke-Step 'app flutter analyze' {
        Push-Location (Join-Path $root 'app')
        try { & $flutter analyze --no-pub } finally { Pop-Location }
    }
}

if (-not $SkipFlutterTest) {
    $dll = Join-Path $root 'app\build\native\sg_js.dll'
    if (-not (Test-Path $dll)) {
        Write-Host '[note] app\build\native\sg_js.dll 未构建；QuickJS 宿主用例将自动 skip（传 -BuildHostSandbox 可编译）。' -ForegroundColor Yellow
    }
    Invoke-Step 'app flutter test --no-pub' {
        Push-Location (Join-Path $root 'app')
        try { & $flutter test --no-pub --reporter compact } finally { Pop-Location }
    }
}

Write-Host "`nALL OFFLINE CHECKS PASSED." -ForegroundColor Green
