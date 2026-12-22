"""Black-box smoke test on a dedicated emulator. Keeps previous notebooks intact."""
import argparse
import json
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET
from pathlib import Path

root = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(root / 'tools' / 'sgp'))
parser = argparse.ArgumentParser()
parser.add_argument('--serial', required=True)
parser.add_argument('--out', type=Path, required=True)
parser.add_argument('--mode', required=True)
args = parser.parse_args()
sys.stdout.reconfigure(encoding='utf-8')
out = args.out
out.mkdir(exist_ok=True, parents=True)
pkg = 'sgline.app'


def adb(*cmd, binary=False, timeout=30):
    data = subprocess.run(['adb', '-s', args.serial, *map(str, cmd)], check=True,
                          stdout=subprocess.PIPE, timeout=timeout).stdout
    return data if binary else data.decode('utf-8', errors='replace').strip()


def shell(*cmd):
    return adb('shell', *cmd)


def launch():
    result = shell('am', 'start', '-W', '-n', f'{pkg}/.MainActivity')
    assert 'Error' not in result, result


def screenshot(name):
    data = adb('exec-out', 'screencap', '-p', binary=True)
    assert data.startswith(b'\x89PNG')
    (out / f'{name}.png').write_bytes(data)


def ui(retry=True):
    for _ in range(3):
        result = shell('uiautomator', 'dump', '/data/local/tmp/sgline-ui.xml')
        if 'dumped' in result: break
        time.sleep(.5)
    else: raise RuntimeError('UI tree unavailable')
    raw = adb('exec-out', 'cat', '/data/local/tmp/sgline-ui.xml', binary=True)
    (out / 'last.xml').write_bytes(raw)
    nodes = [n.attrib for n in ET.fromstring(raw).iter('node')]
    if retry and any(text(n) == 'Bluetooth keeps stopping' for n in nodes):
        click('Close app',nodes=nodes)
        time.sleep(1)
        return ui(False)
    if retry and any('System UI isn' in text(n) for n in nodes):
        click('Wait',nodes=nodes)
        time.sleep(2)
        return ui(False)
    return nodes


def text(n):
    return n.get('text') or n.get('content-desc', '')


def find(*labels, nodes=None, tries=4):
    for _ in range(tries):
        nodes = ui() if nodes is None else nodes
        for name in labels:
            for node in nodes:
                if text(node) == name or (name == 'A4 書寫區' and node['class'].endswith('ViewFactoryHolder')):
                    return list(map(int, re.findall(r'\d+', node['bounds'])))
        last = list(filter(None, map(text, nodes)))
        nodes = None
        time.sleep(.35)
    raise AssertionError((labels, last[:45]))


def click(*labels, **kw):
    x, y, r, b = find(*labels, **kw)
    shell('input', 'tap', (x+r)//2, (y+b)//2)
    time.sleep(.4)


def ink(i):
    x, y, r, b = bounds
    xx = x + int((r-x)*(.12 + .14*(i%5)))
    yy = y + int(min(b-y, (r-x)*1.4)*(.18 + .12*(i//5)))
    shell('input', 'swipe', xx, yy, xx+int((r-x)*.09), yy+45, 155)


def read_page():
    return adb('exec-out', 'run-as', pkg, 'cat', f'files/notes/{book}/pages/001.sgp', binary=True)


def save_log(name):
    page = out / f'{name}.sgp'
    page.write_bytes(read_page())
    data = subprocess.check_output([sys.executable, str(root/'tools/sgp/run.py'), 'verify', str(page)], text=True, encoding='utf8')
    report = json.loads(data)
    assert report['ok'] and report['tail_bytes'] == 0, report
    print(name, report['frames'], 'valid frames', report['sha256'])
    return page


def book_ids():
    if 'notes' not in shell('run-as', pkg, 'ls', 'files').splitlines():
        return set()
    return set(shell('run-as', pkg, 'ls', 'files/notes').splitlines())


def stress():
    baseline = read_page()
    results = []
    for i in range(20):
        ink(i)
        shell('am', 'force-stop', pkg)
        saved = read_page()
        assert len(saved) > len(baseline) and saved.startswith(baseline), (i, len(baseline), len(saved))
        launch()
        reopened = find('A4 書寫區')
        assert reopened == bounds, (i, reopened, bounds)
        assert read_page() == saved, i
        baseline = saved
        results.append(dict(round=i+1, bytes=len(saved), prefix=True, reopened=True))
        (out/'force-stop.json').write_text(json.dumps(results, indent=2))
    save_log('after-20')
    screenshot('after-20')
    print('20/20 force-stop rounds retained previous prefixes and new frames')


try:
    print(adb('install', '-r', '-t', root/'app/build/android/outputs/apk/debug/app-debug.apk', timeout=120))
    shell('am', 'force-stop', pkg)
    shell('wm', 'size', '1200x1920')
    shell('wm', 'density', '240')
    time.sleep(.8)
    launch()
    time.sleep(1.5)
    nodes = ui()
    if any(text(n) == '側欄' for n in nodes):
        click('側欄', nodes=nodes); click('回到書架'); nodes = ui()
    screenshot('shelf')
    before = book_ids()
    click('新的一頁', nodes=nodes)
    bounds = find('A4 書寫區')
    book, = book_ids() - before
    if args.mode == 'stress':
        stress()
    else:
        ink(0); ink(1)
        time.sleep(.75)
        screenshot('ink'); save_log('ink')
        nodes = ui(); print('editor', list(filter(None,map(text,nodes)))[:35])
        click('問', '問，已準備', '問，已準備好', '問 AI', nodes=nodes)
        time.sleep(2)
        screenshot('answer')
        nodes = ui(); print('answer',list(filter(None,map(text,nodes)))[:40])
        click('留下', nodes=nodes)
        nodes = ui()
        if any(text(n) == '展開說明' for n in nodes): click('展開說明',nodes=nodes)
        screenshot('seam'); click('收起說明')
        click('插入'); click('公式 · LaTeX'); click('確定'); time.sleep(1)
        screenshot('formula'); save_log('paper')
        click('圓盤'); time.sleep(1); screenshot('disk'); shell('input', 'keyevent', 'BACK'); time.sleep(.4)
        click('背面'); ink(7); time.sleep(.35); screenshot('back'); click('正面')
        click('新增一頁'); find('A4 書寫區'); ink(5); click('上一頁'); find('A4 書寫區')
        screenshot('reopened'); save_log('reopened')
        if args.mode == 'complete':
            from emulator_extra import complete
            complete(globals())
finally:
    try:
        screenshot('final')
        (out/'runtime.log').write_text(adb('logcat','-d','-t','350','AndroidRuntime:E','*:S'), encoding='utf8')
    finally:
        shell('wm','density','reset'); shell('wm','size','reset')
