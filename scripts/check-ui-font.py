"""Check actual Unicode mappings of the UI typeface, without external dependencies."""
from pathlib import Path
import re
from struct import unpack_from
import sys

ROOT = Path(__file__).resolve().parents[1]
MAIN = ROOT / 'app/src/main'
FONT = MAIN / 'res/font/noto_sans_sc.ttf'


def tables(data):
    size = unpack_from('>H', data, 4)[0]
    for i in range(size):
        name, _, start, length = unpack_from('>4sIII', data, 12 + i * 16)
        yield name, data[start:start + length]


def coverage(cmap):
    result = set()
    for i in range(unpack_from('>H', cmap, 2)[0]):
        platform, encoding, start = unpack_from('>HHI', cmap, 4 + i * 8)
        if platform != 0 and (platform != 3 or encoding not in (1, 10)):
            continue
        fmt = unpack_from('>H', cmap, start)[0]
        if fmt == 12:
            count = unpack_from('>I', cmap, start + 12)[0]
            for j in range(count):
                lo, hi, glyph = unpack_from('>III', cmap, start + 16 + j * 12)
                result.update(range(lo + (glyph == 0), hi + 1))
        elif fmt == 4:
            n = unpack_from('>H', cmap, start + 6)[0] // 2
            for j in range(n):
                pos = start + 14 + j * 2
                hi = unpack_from('>H', cmap, pos)[0]
                lo = unpack_from('>H', cmap, pos + 2 * n + 2)[0]
                delta = unpack_from('>h', cmap, pos + 4 * n + 2)[0]
                off = pos + 6 * n + 2
                dist = unpack_from('>H', cmap, off)[0]
                for code in range(lo, hi + 1):
                    glyph = code if not dist else unpack_from('>H', cmap, off + dist + 2 * (code - lo))[0]
                    if (not dist or glyph) and (glyph + delta) & 0xffff:
                        result.add(code)
    return result


def weight_range(fvar):
    offset, _, count, size = unpack_from('>HHHH', fvar, 4)
    for i in range(count):
        tag, low, default, high = unpack_from('>4siii', fvar, offset + size * i)
        if tag == b'wght':
            return low / 65536, default / 65536, high / 65536
    raise ValueError('Missing wght variation axis')


def interface_characters():
    ui = MAIN / 'kotlin/sgline/app'
    chars = set()
    for path in ui.rglob('*.kt'):
        for line in path.read_text(encoding='utf-8-sig').splitlines():
            if line.strip().startswith(('*', '//', '/*')):
                continue
            for text in re.findall(r'"((?:[^"\\]|\\.)*)"', line):
                chars.update(text)
    for path in (MAIN / 'res').glob('values*/*.xml'):
        chars.update(path.read_text(encoding='utf-8-sig'))
    # Include Han in multiline literals and downstream modules. The math renderer
    # has its own formula fonts, so its TeX symbol tables are not UI text.
    for module in ('app', 'canvas', 'scene', 'math', 'store', 'ai'):
        for path in (ROOT / module / 'src/main/kotlin').rglob('*.kt'):
            chars.update(re.findall(r'[\u3400-\u9fff\uf900-\ufaff\U00020000-\U000323af]', path.read_text(encoding='utf-8-sig')))
    for file in (MAIN / 'assets/transfer').glob('*'):
        if file.suffix in ('.js', '.html'):
            chars.update(file.read_text(encoding='utf-8'))
    chars.update('0123456789')
    return {ord(c) for c in chars if c.isprintable()}


if __name__ == '__main__':
    raw = FONT.read_bytes()
    ttf = dict(tables(raw))
    axes = weight_range(ttf[b'fvar'])
    covered = coverage(ttf[b'cmap'])
    targets = interface_characters()
    missing = sorted(targets - covered)
    print(f'{FONT.name} {len(raw)} bytes, wght min/default/max {axes}, {len(covered)} Unicode mappings')
    print(f'UI and source characters {len(targets)}, missing {len(missing)}')
    for code in missing:
        print(f'U+{code:04X} {chr(code)}')
    sys.exit(1 if missing or axes != (400, 400, 700) else 0)
