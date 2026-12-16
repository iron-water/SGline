"""Locate requirement documents and quote the lines that state them.

Why a script: `findstr` mangles UTF-8 Chinese on this machine, so earlier greps
that "found nothing" were not trustworthy. This reads every doc as UTF-8 and
writes a UTF-8 report, so the result can be inspected directly.

Usage:
    python app/tool/scan_requirements.py
Output:
    docs/evidence/spec-scan.txt
"""

import os
import re

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
OUT = os.path.join(ROOT, "docs", "evidence", "spec-scan.txt")

DOC_EXT = (".md", ".txt", ".mdc")
SKIP_DIRS = {
    "build", ".dart_tool", "node_modules", ".git", "obj", "bin",
    "legacy", ".playwright-mcp", ".avd", "docs/evidence",
}

# Words that appear in a statement of requirements.
KEYWORDS = [
    "笔谈", "无限", "画布", "顶栏", "侧栏", "工具栏", "菜单", "缩放", "多页",
    "性能", "帧", "卡顿", "要求", "必须", "禁止", "不得", "只能", "应该",
    "验收", "交互", "布局", "页面",
]


def walk():
    for base, dirs, files in os.walk(ROOT):
        rel_base = os.path.relpath(base, ROOT).replace("\\", "/")
        dirs[:] = [
            d for d in dirs
            if f"{rel_base}/{d}".lstrip("./") not in SKIP_DIRS and d not in SKIP_DIRS
        ]
        for name in files:
            if name.lower().endswith(DOC_EXT):
                yield os.path.join(base, name)


def main():
    rows = []
    files = sorted(walk())
    for path in files:
        rel = os.path.relpath(path, ROOT).replace("\\", "/")
        try:
            text = open(path, encoding="utf-8", errors="replace").read()
        except OSError:
            continue
        lines = text.splitlines()
        hits = []
        for number, line in enumerate(lines, 1):
            stripped = line.strip()
            if not stripped:
                continue
            if any(word in stripped for word in KEYWORDS):
                hits.append((number, stripped[:180]))
        if hits:
            rows.append((rel, len(lines), hits))

    with open(OUT, "w", encoding="utf-8") as out:
        out.write(f"scanned {len(files)} doc(s) under {ROOT}\n")
        out.write(f"{len(rows)} doc(s) contain requirement keywords\n\n")
        for rel, total, hits in rows:
            out.write(f"===== {rel}  ({total} lines, {len(hits)} hits)\n")
            for number, line in hits[:60]:
                out.write(f"  {number:>5} | {line}\n")
            if len(hits) > 60:
                out.write(f"  ... {len(hits) - 60} more\n")
            out.write("\n")

    # A short index: which docs look like a spec (many 必须/禁止/要求 hits).
    with open(OUT, "a", encoding="utf-8") as out:
        out.write("\n===== index: docs ranked by normative words\n")
        ranked = []
        for rel, total, hits in rows:
            score = sum(
                1 for _, line in hits
                if re.search("(必须|禁止|不得|只能|要求|验收)", line)
            )
            ranked.append((score, rel, total))
        for score, rel, total in sorted(ranked, reverse=True):
            out.write(f"  {score:>3} normative  {rel}  ({total} lines)\n")
    print(f"wrote {OUT}")


if __name__ == "__main__":
    main()
