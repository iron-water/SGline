"""Summarise a `uiautomator dump` XML: one line per node that shows text.

Usage:
    python tool/ui_summary.py docs/evidence/ui-03.xml [--class EditText]

Prints `index | class | text/desc | bounds` so a step can be driven by taps on
real coordinates instead of guessing pixel positions.
"""

import sys
import xml.etree.ElementTree as ET


def bounds_of(node):
    raw = node.get("bounds", "")
    if not raw:
        return None
    left_top, right_bottom = raw.split("][")
    left, top = left_top.lstrip("[").split(",")
    right, bottom = right_bottom.rstrip("]").split(",")
    x = (int(left) + int(right)) // 2
    y = (int(top) + int(bottom)) // 2
    return int(left), int(top), int(right), int(bottom), x, y


def main():
    path = sys.argv[1]
    only_class = None
    for index, arg in enumerate(sys.argv):
        if arg == "--class" and index + 1 < len(sys.argv):
            only_class = sys.argv[index + 1]
    tree = ET.parse(path)
    counter = 0
    for node in tree.iter("node"):
        cls = node.get("class", "")
        text = (node.get("text") or "").strip()
        desc = (node.get("content-desc") or "").strip()
        if only_class and only_class not in cls:
            continue
        if not text and not desc:
            continue
        box = bounds_of(node)
        if box is None:
            continue
        label = text or desc
        kind = "text" if text else "desc"
        print(
            f"{counter:>3} | {cls.split('.')[-1]:<16} | {kind}:{label[:60]!r:<63}"
            f" | tap=({box[4]},{box[5]}) box={box[:4]}"
        )
        counter += 1
    print(f"--- {counter} labelled node(s)")


if __name__ == "__main__":
    main()
