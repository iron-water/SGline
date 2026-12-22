"""Check saved AVD evidence without booting a device or sending any requests."""
from pathlib import Path
import hashlib
import json
import re
import shutil
import subprocess
import sys
import tempfile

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
for image in [full / (name + '.png') for name in screens] + [run / 'stress/after-20.png']:
    data = image.read_bytes()
    if not data.startswith(b'\x89PNG\r\n\x1a\n') or not data.endswith(b'IEND\xaeB`\x82'):
        raise SystemExit('Missing or truncated screenshot '+image.name)
if any('sgline.' in f.read_text(encoding='utf8',errors='replace') for f in run.rglob('crash.log')):
    raise SystemExit('Inspect the Android crash buffer')
print('APK, instrumentation, page logs, interactions, downloads and force-stop records agree.')
