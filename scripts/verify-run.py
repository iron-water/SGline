"""Check saved AVD evidence without booting a device or sending any requests."""
from pathlib import Path
import hashlib
import json
import re
import shutil
import subprocess
import sys
import tempfile
import zipfile

root = Path(__file__).resolve().parent.parent
run = Path(sys.argv[1])
report = json.loads((run/'result.json').read_text(encoding='utf-8-sig'))
required = {'app', 'ai', 'math', 'canvas', 'complete', 'stress'}
if not (report['passed'] is True and report['finished'] is True and report['mode'] == 'all'
        and required == set(report['stages']) and all(v is True for v in report['stages'].values())):
    raise SystemExit('One or more stages did not complete')
apk = Path(sys.argv[2]) if len(sys.argv)>2 else root/'app/build/android/outputs/apk/debug/app-debug.apk'
if hashlib.sha256(apk.read_bytes()).hexdigest() != report['apk'].lower():
    raise SystemExit('The APK differs from the tested build')
def verify_formula_assets(package):
    files = set(package.namelist())
    if 'lib/x86_64/libsg_js.so' not in files:
        raise SystemExit('Missing QuickJS-ng library')
    prefix = 'assets/sgmath/'
    assets = root/'math/src/main/assets/sgmath'
    expected = {prefix + asset.relative_to(assets).as_posix() for asset in assets.rglob('*') if asset.is_file()}
    if expected != {name for name in files if name.startswith(prefix) and not name.endswith('/')}:
        raise SystemExit('Unexpected or missing formula assets in the APK')
    for asset in assets.rglob('*'):
        if asset.is_file():
            key = prefix + asset.relative_to(root/'math/src/main/assets/sgmath').as_posix()
            if package.read(key) != asset.read_bytes():
                raise SystemExit('Formula asset differs from source ' + key)
    if package.read(prefix+'licenses/huarangmeng-latex-MIT.txt') != (root/'math/LICENSE-latex.txt').read_bytes():
        raise SystemExit('Missing or modified upstream license')

# A saved run from before the formula probes can still be verified against its archived APK.
with zipfile.ZipFile(apk) as package:
    has_probes = 'assets/sgmath/licenses/huarangmeng-latex-MIT.txt' in package.namelist()
    if has_probes or report.get('formulaEvidence'):
        if report.get('formulaEvidence') != 1 or not has_probes:
            raise SystemExit('Formula evidence version does not match the APK')
        if report.get('abi') != 'x86_64' or str(report.get('api')) != '36':
            raise SystemExit('Expected an x86_64 API 36 verification run')
        verify_formula_assets(package)
for module in ('ai','math','canvas','app'):
    output = (run/f'{module}.txt').read_text(encoding='utf-8-sig')
    count = re.search(r'(?m)^OK \(([1-9]\d*) tests?\)',output)
    if not count or re.search(r'FAILURES!!!|INSTRUMENTATION_FAILED|Process crashed', output):
        raise SystemExit(f'Invalid instrumentation result for {module}')
    print(module, count.group(1))

def verify(*args):
    subprocess.run([sys.executable,root/'tools/checks/run.py',*args],check=True)

full = run/'complete'
with tempfile.TemporaryDirectory() as temp:
    for step in ('ink','paper','reopened'):
        shutil.copyfile(full/(step+'.sgp'),Path(temp)/(step+'.sgp'))
    verify('paper','--dir',temp)
verify('verify','--strict',*sorted(full.glob('*.sgp')))
verify('stress','--sgp',run/'stress/after-20.sgp','--force-stop',run/'stress/force-stop.json')
interactions = json.loads((full/'interactions.json').read_text(encoding='utf8'))
for kind in ('choice','answered-choice','fill','steps','figure','plot','mindmap','component','organized'):
    key = 'choice answer' if kind == 'answered-choice' else kind
    if (full/(kind+'.sgp')).stat().st_size != interactions[key]: raise SystemExit('Missing edit for '+kind)
if not re.fullmatch(r'10 格裡碰過 \d+ 格', interactions.get('course grid', '')):
    raise SystemExit('Incomplete course grid')
labels = interactions.get('memory', [])
if not any('未命名，第 1 頁' in label for label in labels) or any(re.search(r'\b[0-9a-f]{32}，第', label) for label in labels):
    raise SystemExit('Invalid notebook label in memory')
received = interactions['paired upload and download']['bytes']
for key, marker in {'md': b'SGline roundtrip', 'tex': b'\\frac', 'png': b'\x89PNG', 'pdf': b'%PDF'}.items():
    data = (full/f'received.{key}').read_bytes()
    if len(data) != received.get(key) or marker not in data:
        raise SystemExit('Invalid transfer for '+key)
screens = ('shelf ink answer seam formula disk back reopened after-transfer courses topic record '
           'memory choice answered-choice fill steps plot figure mindmap component organized final').split()
timings = (run/'formula-timing.tsv').read_text(encoding='utf8').splitlines() if has_probes else []
if has_probes and len(timings) != 3:
    raise SystemExit('Expected all three timing series')
for row, expected in zip(timings, ('layout', 'layout-and-draw', 'cached-and-draw')):
    name, median, p95, raw = row.split('\t')
    samples = sorted(map(int, raw.split(',')))
    if name != expected or len(samples) != 1000 or samples[0] < 0 or (samples[499], samples[949]) != (int(median), int(p95)):
        raise SystemExit('Timing sample count or percentiles disagree for ' + expected)
    print(f'{name} on emulator debug build, median {int(median)/1e6:.4f} ms, p95 {int(p95)/1e6:.4f} ms')
images = [full / (name + '.png') for name in screens] + [run / 'stress/after-20.png']
if has_probes:
    images.extend([run/'formula-sheet.png', run/'formula-circle.png'])
for image in images:
    data = image.read_bytes()
    if not data.startswith(b'\x89PNG\r\n\x1a\n') or not data.endswith(b'IEND\xaeB`\x82'):
        raise SystemExit('Missing or truncated screenshot '+image.name)
if any('sgline.' in f.read_text(encoding='utf8',errors='replace') for f in run.rglob('crash.log')):
    raise SystemExit('Inspect the Android crash buffer')
print('APK, instrumentation, page logs, interactions, downloads and force-stop records agree.')
