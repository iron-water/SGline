<#
.SYNOPSIS
    SGline MIT 公理设计架构边界守卫（严格下三角矩阵检查）。

.DESCRIPTION
    以机械断言检查：
      1. app/lib 分层导入矩阵严格下三角（无上三角反向依赖、无模块间双向环）。
      2. 纯 Dart 核心层（core/model, format, vault, history, math, ai, compute）不导入 package:flutter/。
      3. 纯墨迹层（ink/**）不导入 features/、core/ai、core/compute、core/vault、flutter_riverpod。
      4. 已废弃的无限画布 API 不得回流（growCanvasFor / addStrokeAndGrow / replaceStrokesGrowing / insertBlocksGrowing）。
      5. app/pubspec.yaml 声明的第三方/本地包必须在 lib/、test/ 或 integration_test/ 中至少被导入一次。
      6. Android network_security_config.xml 不得在 base-config 中全局放行明文 HTTP。
#>
[CmdletBinding()]
param([string]$Root)

$ErrorActionPreference = 'Stop'
if (-not $Root) { $Root = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path }
$Root = (Resolve-Path $Root).Path

$py = @'
import pathlib, re, sys
from collections import defaultdict

root = pathlib.Path(sys.argv[1]).resolve()
app = root / 'app'
lib = app / 'lib'
errors = []

# Layer rank: lower number may NOT import higher number.
# Peer modules with the same rank are orthogonal unless explicitly allowed.
LAYER_RANK = {
    'core/model': 10,
    'core/format': 20,
    'core/vault': 21,
    'core/history': 22,
    'core/math': 22,
    'core/ai': 20,
    'core/compute': 25,
    'core/perf': 26,
    'core/diagnostics': 26,
    'ui': 30,
    'l10n': 30,
    'ink/geometry': 40,
    'ink/input': 40,
    'ink/ops': 40,
    'ink/export': 41,
    'ink/render': 42,
    'features/settings': 50,
    'features/library': 51,
    'features/editor': 52,
    'root': 60,
}

# Explicit forbidden cross-module edges (orthogonality under Axiom 1)
ORTHOGONAL_FORBIDDEN = {
    'core/ai': {'core/format', 'core/vault', 'core/history', 'core/math', 'core/compute'},
    'core/format': {'core/ai', 'core/compute', 'core/vault'},
    'core/vault': {'core/ai', 'core/compute'},
    'core/compute': {'core/format', 'core/vault', 'core/history', 'core/math'},
    'ink/geometry': {'core/ai', 'core/compute', 'core/vault', 'core/format', 'core/history', 'ui', 'l10n'},
    'ink/input': {'core/ai', 'core/compute', 'core/vault', 'core/format', 'core/history', 'ui', 'l10n'},
    'ink/ops': {'core/ai', 'core/compute', 'core/vault', 'core/format', 'core/history', 'ui', 'l10n'},
    'ink/export': {'core/ai', 'core/compute', 'core/vault', 'core/format', 'core/history', 'ui', 'l10n'},
    'ink/render': {'core/ai', 'core/compute', 'core/vault', 'core/format', 'core/history'},
}

PURE_DART_BUCKETS = {
    'core/model', 'core/format', 'core/vault', 'core/history',
    'core/math', 'core/ai', 'core/compute',
}

def bucket_of(rel: str) -> str:
    parts = rel.split('/')
    if parts[0] in ('main.dart', 'app.dart'):
        return 'root'
    if parts[0] in ('ui', 'l10n'):
        return parts[0]
    if len(parts) >= 2:
        return f'{parts[0]}/{parts[1]}'
    return parts[0]

import_re = re.compile(r"""^\s*(?:import|export|part)\s+['"]([^'"]+)['"]""", re.MULTILINE)
dart_files = sorted(lib.rglob('*.dart'))
bucket_edges = defaultdict(set)
imported_packages = set()

for path in dart_files:
    rel = str(path.relative_to(lib)).replace('\\', '/')
    sb = bucket_of(rel)
    if sb not in LAYER_RANK:
        errors.append(f'[unknown-bucket] {rel} -> bucket "{sb}" 未登记在 LAYER_RANK（请同步更新 axiomatic-design.md 与守卫脚本）')
        continue
    text = path.read_text(encoding='utf-8', errors='ignore')
    for m in import_re.finditer(text):
        uri = m.group(1)
        if uri.startswith('dart:'):
            continue
        if uri.startswith('package:'):
            pkg = uri[len('package:'):].split('/', 1)[0]
            imported_packages.add(pkg)
            if pkg == 'flutter' and sb in PURE_DART_BUCKETS:
                errors.append(f'[pure-dart] {rel} ({sb}) 不得导入 {uri}')
            if pkg == 'flutter_riverpod' and sb.startswith('ink/'):
                errors.append(f'[ink-isolation] {rel} ({sb}) 不得导入 {uri}')
            if pkg != 'sgline':
                continue
            target = (lib / uri[len('package:sgline/'):]).resolve()
        else:
            target = (path.parent / uri).resolve()
        if not target.exists() or lib not in target.parents:
            continue
        trel = str(target.relative_to(lib)).replace('\\', '/')
        tb = bucket_of(trel)
        if sb == tb:
            continue
        bucket_edges[sb].add(tb)
        if tb not in LAYER_RANK:
            continue
        if LAYER_RANK[tb] > LAYER_RANK[sb]:
            errors.append(f'[upper-triangle] {rel} ({sb}:{LAYER_RANK[sb]}) -> {trel} ({tb}:{LAYER_RANK[tb]})')
        elif LAYER_RANK[tb] == LAYER_RANK[sb] and sb != tb:
            if tb in ORTHOGONAL_FORBIDDEN.get(sb, set()):
                errors.append(f'[orthogonal] {rel} ({sb}) -> {trel} ({tb})')
        if tb in ORTHOGONAL_FORBIDDEN.get(sb, set()) and LAYER_RANK[tb] < LAYER_RANK[sb]:
            errors.append(f'[orthogonal] {rel} ({sb}) -> {trel} ({tb})')

# Also collect package imports from test/ and integration_test/
for folder in ('test', 'integration_test'):
    d = app / folder
    if not d.exists():
        continue
    for path in d.rglob('*.dart'):
        text = path.read_text(encoding='utf-8', errors='ignore')
        for m in import_re.finditer(text):
            uri = m.group(1)
            if uri.startswith('package:'):
                imported_packages.add(uri[len('package:'):].split('/', 1)[0])

# Cycle detection across buckets (DFS)
color = {}
def dfs(u, stack):
    color[u] = 1
    for v in sorted(bucket_edges.get(u, ())):
        if color.get(v) == 1:
            cyc = ' -> '.join(stack[stack.index(v):] + [v])
            errors.append(f'[bucket-cycle] {cyc}')
        elif color.get(v, 0) == 0:
            dfs(v, stack + [v])
    color[u] = 2

for b in sorted(LAYER_RANK):
    if color.get(b, 0) == 0:
        dfs(b, [b])

# Forbidden retired infinite-canvas APIs
retired_re = re.compile(r'\b(growCanvasFor|addStrokeAndGrow|replaceStrokesGrowing|insertBlocksGrowing)\b')
for folder in ('lib', 'test', 'integration_test'):
    d = app / folder
    if not d.exists():
        continue
    for path in d.rglob('*.dart'):
        text = path.read_text(encoding='utf-8', errors='ignore')
        for i, line in enumerate(text.splitlines(), 1):
            if retired_re.search(line):
                rel = str(path.relative_to(app)).replace('\\', '/')
                errors.append(f'[retired-api] app/{rel}:{i}: {line.strip()}')

# Unused pubspec.yaml dependencies (ignore SDK / lint / test-runner packages)
ignore_pkgs = {'flutter', 'flutter_localizations', 'flutter_test', 'integration_test', 'flutter_lints', 'test'}
pubspec = (app / 'pubspec.yaml').read_text(encoding='utf-8')
section = None
for line in pubspec.splitlines():
    if re.match(r'^(dependencies|dev_dependencies):\s*$', line):
        section = line.split(':')[0]
        continue
    if re.match(r'^[a-zA-Z_]', line):
        section = None
        continue
    if section:
        m = re.match(r'^  ([a-zA-Z0-9_]+):', line)
        if m:
            pkg = m.group(1)
            if pkg not in ignore_pkgs and pkg not in imported_packages:
                errors.append(f'[unused-dep] app/pubspec.yaml ({section}): "{pkg}" 在 lib/test/integration_test 中无任何导入')

# Android network_security_config.xml check
nsc = app / 'android/app/src/main/res/xml/network_security_config.xml'
if nsc.exists():
    nsc_text = nsc.read_text(encoding='utf-8')
    if re.search(r'<base-config[^>]*cleartextTrafficPermitted\s*=\s*"true"', nsc_text):
        errors.append('[cleartext-http] network_security_config.xml 的 <base-config> 禁止全局开启 cleartextTrafficPermitted="true"')

if errors:
    print(f'ARCHITECTURE GUARD FAILED ({len(errors)} issue(s)):')
    for e in errors:
        print('  -', e)
    sys.exit(1)

print(f'ARCHITECTURE GUARD OK: {len(dart_files)} Dart files, strict lower-triangular matrix, 0 cycles, 0 unused deps.')
'@

$py | python - $Root
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
