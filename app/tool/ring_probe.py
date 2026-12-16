"""Find long horizontal runs of a colour in a screenshot.

Used to check whether the jump highlight ring (the theme's vermilion primary) is
on screen: a ring drawn around a block produces two long horizontal runs, one at
its top edge and one at its bottom edge.

Usage:
    python app/tool/ring_probe.py shot.png [r,g,b] [min_run]
"""

import sys

from PIL import Image

PRIMARY = (0xC4, 0x55, 0x3B)  # Palette.vermilion, the light theme primary


def main():
    path = sys.argv[1]
    target = PRIMARY
    if len(sys.argv) > 2 and "," in sys.argv[2]:
        target = tuple(int(part) for part in sys.argv[2].split(","))
    min_run = int(sys.argv[3]) if len(sys.argv) > 3 else 100

    image = Image.open(path).convert("RGB")
    width, height = image.size
    pixels = image.load()
    runs = []
    for y in range(height):
        run = 0
        for x in range(width):
            r, g, b = pixels[x, y]
            if abs(r - target[0]) < 20 and abs(g - target[1]) < 20 and abs(b - target[2]) < 20:
                run += 1
                continue
            if run >= min_run:
                runs.append((y, x - run, run))
            run = 0
        if run >= min_run:
            runs.append((y, width - run, run))
    print(f"{path}: size={image.size} long_runs={len(runs)}")
    for y, x, length in runs[:12]:
        print(f"  y={y} x={x} len={length}")


if __name__ == "__main__":
    main()
