"""Compare two screenshots and report how many pixels differ.

Used to prove a transient highlight (the ring drawn when the graph page jumps to
a note paragraph) was actually on screen: one screenshot is taken while the ring
is up, one after it expires, and the region that changed is reported.

Usage:
    python app/tool/image_diff.py before.png after.png [--box x0,y0,x1,y1]
"""

import sys

from PIL import Image, ImageChops


def main():
    before = Image.open(sys.argv[1]).convert("RGB")
    after = Image.open(sys.argv[2]).convert("RGB")
    if before.size != after.size:
        print(f"size differs: {before.size} vs {after.size}")
        return
    box = None
    if "--box" in sys.argv:
        raw = sys.argv[sys.argv.index("--box") + 1]
        box = tuple(int(part) for part in raw.split(","))
        before = before.crop(box)
        after = after.crop(box)
    diff = ImageChops.difference(before, after)
    bbox = diff.getbbox()
    changed = sum(1 for pixel in diff.getdata() if pixel != (0, 0, 0))
    total = before.size[0] * before.size[1]
    print(f"size={before.size} changed_pixels={changed} of {total}")
    print(f"changed_bbox={bbox}")
    if bbox:
        print(f"changed_ratio={changed / total:.4%}")


if __name__ == "__main__":
    main()
