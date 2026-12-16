"""List short labelled nodes (chips, buttons) from a UI dump with tap points.

Usage:
    python app/tool/chips.py docs/evidence/ui-30-canvas.xml [--max 30]
"""

import re
import sys

NODE = re.compile(
    r'content-desc="([^"]{1,60})"[^>]*?bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"'
)
SKIP_PREFIX = ("笔谈",)


def main():
    path = sys.argv[1]
    limit = 30
    if "--max" in sys.argv:
        limit = int(sys.argv[sys.argv.index("--max") + 1])
    text = open(path, encoding="utf-8").read()
    seen = set()
    for match in NODE.finditer(text):
        label = match.group(1)
        if label.startswith(SKIP_PREFIX) or len(label) > limit:
            continue
        left, top, right, bottom = (int(match.group(i)) for i in range(2, 6))
        tap = ((left + right) // 2, (top + bottom) // 2)
        key = (label, tap)
        if key in seen:
            continue
        seen.add(key)
        print(f"{label!r:30} tap=({tap[0]},{tap[1]})")


if __name__ == "__main__":
    main()
