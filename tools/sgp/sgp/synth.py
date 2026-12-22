"""Deterministic synthetic handwriting (page coordinates 595 x 842 pt).

The generator replaces a real S Pen while no hardware is available: it writes
handwritten-style math and notes with pressure/tilt/timing, draws circles,
arrows, underlines, check/cross marks and scribbles, and emits complete
``Edit`` transactions in the same shape the app persists (see Scene.kt).

All randomness comes from a seeded ``random.Random``; the same seed produces
identical bytes.  Points are plain ``Pt`` values with x/y in page points,
pressure in [0.05, 1.0], tilt in [-1, 1] and ``ms`` relative to stroke start.
"""

from __future__ import annotations

import json
import math
import random
from dataclasses import dataclass
from datetime import datetime, timezone
from typing import Any, Callable, Dict, Iterable, List, Mapping, Optional, Sequence, Tuple

from .scene import (
    PAGE_H,
    PAGE_W,
    Author,
    Box,
    Brush,
    Edit,
    Item,
    Obj,
    Page,
    Pt,
    QA,
    Side,
    Stroke,
    Tool,
)

__all__ = [
    "BASE_SEED",
    "BASE_TIME_MS",
    "INK_BLACK",
    "INK_BLUE",
    "INK_RED",
    "HIGHLIGHT_YELLOW",
    "AI_GREEN",
    "AI_GREEN_TEMP",
    "Ink",
    "Inkpen",
    "PageBuilder",
    "PRESET_NAMES",
    "supported_chars",
    "build_preset",
]

BASE_SEED = 20261222
BASE_TIME_MS = int(datetime(2026, 12, 22, 9, 0, tzinfo=timezone.utc).timestamp() * 1000)

# Ink palette used by the synthetic samples (ARGB; greens belong to AI).
INK_BLACK = 0xFF232323
INK_BLUE = 0xFF1D4ED8
INK_RED = 0xFFC62828
HIGHLIGHT_YELLOW = 0x66FFC83D
AI_GREEN = 0xFF2E7D32
AI_GREEN_TEMP = 0xFF66BB6A


# --------------------------------------------------------------------------- #
# Single-stroke vector font (normalized: x 0..advance, y 0 top .. 1 baseline)
# --------------------------------------------------------------------------- #


def _ellipse(cx: float, cy: float, rx: float, ry: float, *, n: int = 10,
             start: float = -math.pi / 2, turns: float = 1.04) -> List[Tuple[float, float]]:
    pts: List[Tuple[float, float]] = []
    for k in range(n + 1):
        a = start + math.tau * turns * k / n
        pts.append((cx + rx * math.cos(a), cy + ry * math.sin(a)))
    return pts


def _dot(cx: float, cy: float) -> List[Tuple[float, float]]:
    return [(cx, cy), (cx + 0.014, cy + 0.03)]


def _lemniscate(n: int = 14, turns: float = 1.02) -> List[Tuple[float, float]]:
    pts: List[Tuple[float, float]] = []
    for k in range(n + 1):
        t = math.tau * turns * k / n
        s = math.sin(t)
        d = 1.0 + s * s
        pts.append((0.31 + 0.26 * math.cos(t) / d, 0.58 + 0.30 * s * math.cos(t) / d))
    return pts


def _build_glyphs() -> Dict[str, Tuple[float, List[List[Tuple[float, float]]]]]:
    g: Dict[str, Tuple[float, List[List[Tuple[float, float]]]]] = {}

    def add(ch: str, adv: float, *strokes: Sequence[Tuple[float, float]]) -> None:
        g[ch] = (adv, [list(s) for s in strokes])

    # digits
    add("0", .56, _ellipse(.28, .51, .22, .46))
    add("1", .46, [(.14, .30), (.30, .07), (.30, .98)])
    add("2", .55, [(.08, .30), (.20, .06), (.42, .10), (.46, .33), (.10, .98), (.50, .98)])
    add("3", .55, [(.08, .14), (.32, .04), (.46, .22), (.25, .46), (.48, .66), (.36, .95), (.06, .90)])
    add("4", .58, [(.38, .06), (.06, .68), (.52, .68)], [(.38, .30), (.38, .98)])
    add("5", .55, [(.46, .07), (.16, .06), (.12, .44), (.36, .38), (.50, .60), (.36, .96), (.06, .90)])
    add("6", .55, [(.42, .08), (.18, .36), (.10, .70), (.28, .97), (.47, .74), (.28, .52), (.10, .72)])
    add("7", .54, [(.06, .08), (.48, .08), (.24, .97)])
    add("8", .56, [(.28, .06), (.08, .24), (.28, .47), (.48, .26), (.28, .06)],
        [(.28, .47), (.06, .74), (.28, .97), (.50, .74), (.28, .47)])
    add("9", .56, [(.50, .30), (.28, .06), (.08, .28), (.30, .50), (.50, .30), (.46, .66), (.30, .97)])

    # lowercase
    add("a", .52, [(.13, .58), (.22, .47), (.38, .50), (.42, .64), (.42, .98)],
        [(.42, .62), (.28, .46), (.10, .60), (.08, .86), (.24, .98), (.42, .88)])
    add("b", .52, [(.10, .02), (.10, .98)], [(.10, .62), (.30, .46), (.46, .64), (.36, .94), (.10, .90)])
    add("c", .50, [(.44, .58), (.26, .46), (.08, .64), (.14, .90), (.38, .96), (.46, .84)])
    add("d", .52, [(.42, .04), (.42, .98)], [(.42, .62), (.26, .46), (.08, .62), (.10, .90), (.30, .97), (.42, .84)])
    add("e", .50, [(.10, .74), (.42, .70), (.40, .54), (.22, .46), (.08, .64), (.12, .90), (.36, .97), (.44, .86)])
    add("f", .44, [(.44, .06), (.30, .02), (.20, .18), (.20, .98)], [(.04, .46), (.40, .48)])
    add("g", .52, [(.42, .56), (.24, .46), (.08, .62), (.12, .88), (.34, .94), (.44, .72)],
        [(.42, .48), (.42, 1.16), (.24, 1.28), (.06, 1.16)])
    add("h", .50, [(.10, .02), (.10, .98)], [(.10, .66), (.28, .46), (.42, .60), (.42, .98)])
    add("i", .34, [(.20, .44), (.20, .98)], _dot(.20, .18))
    add("j", .38, [(.26, .44), (.26, 1.10), (.12, 1.24), (.04, 1.10)], _dot(.26, .18))
    add("k", .48, [(.10, .02), (.10, .98)], [(.42, .46), (.12, .68), (.44, .98)])
    add("l", .32, [(.18, .04), (.18, .98)])
    add("m", .62, [(.08, .44), (.08, .98)], [(.08, .66), (.20, .46), (.32, .62), (.32, .98)],
        [(.32, .62), (.46, .46), (.56, .64), (.56, .98)])
    add("n", .50, [(.08, .44), (.08, .98)], [(.08, .64), (.24, .46), (.40, .62), (.40, .98)])
    add("o", .50, _ellipse(.26, .72, .20, .27, n=8, turns=1.06))
    add("p", .52, [(.10, .44), (.10, 1.20)], [(.10, .62), (.28, .46), (.46, .64), (.36, .92), (.10, .88)])
    add("q", .52, [(.42, .46), (.42, 1.20)], [(.42, .62), (.26, .46), (.08, .64), (.12, .90), (.34, .94), (.42, .80)])
    add("r", .44, [(.10, .44), (.10, .98)], [(.10, .64), (.26, .46), (.42, .50)])
    add("s", .48, [(.42, .52), (.26, .44), (.10, .54), (.22, .70), (.40, .82), (.30, .97), (.06, .90)])
    add("t", .44, [(.22, .10), (.22, .86), (.34, .97), (.44, .88)], [(.04, .40), (.42, .42)])
    add("u", .50, [(.08, .46), (.08, .82), (.22, .97), (.40, .78), (.40, .46)], [(.40, .46), (.40, .98)])
    add("v", .50, [(.06, .46), (.24, .97), (.44, .46)])
    add("w", .60, [(.04, .46), (.16, .97), (.30, .60), (.42, .97), (.56, .46)])
    add("x", .50, [(.08, .46), (.42, .97)], [(.42, .46), (.08, .97)])
    add("y", .48, [(.06, .46), (.24, .94)], [(.42, .46), (.18, 1.06), (.06, 1.20)])
    add("z", .50, [(.08, .48), (.42, .46), (.08, .96), (.44, .95)])

    # uppercase
    add("A", .56, [(.04, .98), (.28, .04), (.52, .98)], [(.14, .64), (.42, .64)])
    add("B", .54, [(.08, .06), (.08, .98)], [(.08, .06), (.38, .10), (.42, .28), (.22, .46), (.10, .50)],
        [(.10, .50), (.42, .56), (.46, .80), (.34, .96), (.08, .98)])
    add("C", .54, [(.46, .20), (.30, .04), (.10, .24), (.08, .70), (.26, .96), (.46, .84)])
    add("D", .56, [(.08, .06), (.08, .98)], [(.08, .06), (.36, .14), (.48, .50), (.36, .90), (.08, .98)])
    add("E", .52, [(.44, .08), (.10, .06), (.10, .98), (.46, .98)], [(.10, .50), (.38, .50)])
    add("F", .50, [(.44, .08), (.10, .06), (.10, .98)], [(.10, .50), (.36, .50)])
    add("G", .56, [(.46, .20), (.28, .05), (.08, .30), (.10, .76), (.30, .96), (.47, .80), (.47, .56), (.28, .56)])
    add("H", .56, [(.10, .06), (.10, .98)], [(.46, .06), (.46, .98)], [(.10, .52), (.46, .52)])
    add("I", .40, [(.20, .06), (.20, .98)], [(.06, .06), (.34, .06)], [(.06, .98), (.34, .98)])
    add("J", .50, [(.40, .06), (.40, .80), (.24, .97), (.06, .84)])
    add("K", .54, [(.10, .06), (.10, .98)], [(.44, .06), (.10, .54), (.46, .98)])
    add("L", .48, [(.10, .06), (.10, .98), (.44, .98)])
    add("M", .60, [(.08, .98), (.08, .06), (.30, .56), (.52, .06), (.52, .98)])
    add("N", .56, [(.10, .98), (.10, .06), (.46, .98), (.46, .06)])
    add("O", .56, _ellipse(.28, .52, .22, .45))
    add("P", .52, [(.10, .06), (.10, .98)], [(.10, .06), (.40, .12), (.44, .34), (.30, .52), (.10, .54)])
    add("Q", .58, _ellipse(.28, .52, .22, .45), [(.34, .74), (.52, 1.02)])
    add("R", .54, [(.10, .06), (.10, .98)], [(.10, .06), (.40, .12), (.44, .34), (.30, .52), (.10, .54)],
        [(.22, .54), (.44, .98)])
    add("S", .52, [(.44, .18), (.26, .05), (.10, .20), (.24, .46), (.42, .62), (.34, .94), (.08, .88)])
    add("T", .52, [(.04, .06), (.48, .06)], [(.26, .06), (.26, .98)])
    add("U", .54, [(.10, .06), (.10, .76), (.26, .97), (.44, .78), (.44, .06)])
    add("V", .54, [(.04, .06), (.26, .98), (.50, .06)])
    add("W", .60, [(.04, .06), (.16, .98), (.30, .40), (.42, .98), (.56, .06)])
    add("X", .54, [(.08, .06), (.46, .98)], [(.46, .06), (.08, .98)])
    add("Y", .52, [(.06, .06), (.26, .50), (.46, .06)], [(.26, .50), (.26, .98)])
    add("Z", .52, [(.08, .06), (.44, .06), (.08, .98), (.46, .98)])

    # symbols
    add("+", .50, [(.08, .56), (.42, .56)], [(.25, .28), (.25, .86)])
    add("-", .48, [(.08, .58), (.40, .57)])
    add("=", .50, [(.08, .46), (.42, .45)], [(.08, .68), (.42, .67)])
    add("×", .50, [(.10, .42), (.40, .76)], [(.40, .42), (.10, .76)])
    add("÷", .50, [(.08, .58), (.42, .58)], _dot(.25, .34), _dot(.25, .78))
    add("(", .34, [(.32, .04), (.16, .30), (.14, .70), (.30, 1.0)])
    add(")", .34, [(.06, .04), (.22, .30), (.24, .70), (.08, 1.0)])
    add("[", .40, [(.34, .04), (.16, .06), (.16, .98), (.34, .98)])
    add("]", .40, [(.08, .06), (.26, .04), (.26, .98), (.08, .98)])
    add("{", .40, [(.34, .04), (.20, .16), (.24, .42), (.10, .50), (.24, .58), (.20, .88), (.34, 1.0)])
    add("}", .40, [(.06, .04), (.20, .16), (.16, .42), (.30, .50), (.16, .58), (.20, .88), (.06, 1.0)])
    add(",", .28, [(.16, .86), (.14, .98), (.06, 1.10)])
    add(".", .26, _dot(.14, .90))
    add(":", .30, _dot(.16, .52), _dot(.16, .90))
    add(";", .30, _dot(.16, .52), [(.16, .86), (.13, .99), (.06, 1.10)])
    add("?", .50, [(.10, .20), (.24, .04), (.42, .16), (.34, .44), (.22, .56), (.22, .74)], _dot(.22, .92))
    add("!", .34, [(.18, .06), (.18, .72)], _dot(.18, .90))
    add("/", .48, [(.08, .98), (.40, .04)])
    add("\\", .48, [(.08, .04), (.40, .98)])
    add("|", .30, [(.16, .02), (.16, 1.0)])
    add("<", .48, [(.40, .30), (.10, .56), (.40, .84)])
    add(">", .48, [(.08, .30), (.38, .56), (.08, .84)])
    add("≤", .50, [(.40, .26), (.10, .50), (.40, .74)], [(.10, .96), (.40, .96)])
    add("≥", .50, [(.08, .26), (.38, .50), (.08, .74)], [(.10, .96), (.40, .96)])
    add("≠", .50, [(.08, .44), (.42, .43)], [(.08, .66), (.42, .65)], [(.14, .90), (.38, .24)])
    add("≈", .50, [(.08, .50), (.16, .44), (.26, .52), (.36, .46), (.42, .47)],
        [(.08, .70), (.16, .64), (.26, .72), (.36, .66), (.42, .67)])
    add("±", .52, [(.08, .50), (.42, .50)], [(.25, .22), (.25, .78)], [(.08, .96), (.42, .96)])
    add("→", .58, [(.06, .56), (.48, .56)], [(.32, .36), (.50, .56), (.32, .76)])
    add("←", .58, [(.52, .56), (.10, .56)], [(.26, .36), (.08, .56), (.26, .76)])
    add("∞", .62, _lemniscate())
    add("√", .58, [(.04, .62), (.12, .56), (.24, .92), (.40, .06), (.56, .06)])
    add("∫", .40, [(.42, .04), (.28, .16), (.26, .50), (.22, .86), (.08, 1.0)])
    add("∑", .54, [(.46, .06), (.10, .06), (.32, .50), (.10, .98), (.48, .98)])
    add("π", .56, [(.06, .44), (.50, .40)], [(.20, .44), (.20, .96)], [(.40, .42), (.38, .90), (.46, .98)])
    add("θ", .52, _ellipse(.26, .50, .20, .46), [(.09, .50), (.43, .50)])
    add("α", .58, [(.48, .52), (.30, .44), (.10, .62), (.10, .86), (.30, .96), (.44, .80)],
        [(.44, .56), (.40, .84), (.50, .96), (.56, .90)])
    add("β", .56, [(.12, 1.18), (.12, .30), (.26, .06), (.44, .20), (.32, .46), (.14, .50)],
        [(.14, .50), (.44, .62), (.46, .86), (.28, .96), (.12, .86)])
    add("γ", .52, [(.06, .46), (.22, .94), (.44, .46)], [(.26, .86), (.20, 1.18), (.08, 1.14)])
    add("Δ", .56, [(.26, .06), (.04, .98), (.50, .98), (.26, .06)])
    add("°", .36, _ellipse(.18, .18, .11, .12, n=6))
    add("^", .50, [(.08, .40), (.26, .10), (.44, .40)])
    add("_", .52, [(.02, 1.08), (.50, 1.08)])
    add("*", .50, [(.25, .30), (.25, .74)], [(.08, .42), (.42, .62)], [(.42, .42), (.08, .62)])
    add("'", .26, [(.16, .04), (.12, .20)])
    add('"', .36, [(.12, .04), (.08, .20)], [(.26, .04), (.22, .20)])
    return g


GLYPHS = _build_glyphs()
ALIASES = {
    "−": "-",
    "–": "-",
    "—": "-",
    "’": "'",
    "‘": "'",
    "“": '"',
    "”": '"',
}


def supported_chars() -> str:
    """Sorted characters accepted by ``Inkpen.write`` (space is implicit)."""
    return "".join(sorted(set(GLYPHS) | set(ALIASES)))


# --------------------------------------------------------------------------- #
# Geometry helpers
# --------------------------------------------------------------------------- #


def _chaikin(points: Sequence[Tuple[float, float]], iterations: int = 2) -> List[Tuple[float, float]]:
    pts = list(points)
    for _ in range(iterations):
        if len(pts) < 3:
            break
        out = [pts[0]]
        for i in range(len(pts) - 1):
            ax, ay = pts[i]
            bx, by = pts[i + 1]
            out.append((ax * 0.75 + bx * 0.25, ay * 0.75 + by * 0.25))
            out.append((ax * 0.25 + bx * 0.75, ay * 0.25 + by * 0.75))
        out.append(pts[-1])
        pts = out
    return pts


def _resample(points: Sequence[Tuple[float, float]], step: float) -> List[Tuple[float, float]]:
    if len(points) <= 1:
        return list(points)
    cum = [0.0]
    for i in range(1, len(points)):
        dx = points[i][0] - points[i - 1][0]
        dy = points[i][1] - points[i - 1][1]
        cum.append(cum[-1] + math.hypot(dx, dy))
    total = cum[-1]
    if total <= 1e-9:
        return [points[0]]
    n = max(1, math.ceil(total / max(step, 1e-6)))
    out: List[Tuple[float, float]] = []
    j = 0
    for k in range(n + 1):
        target = total * k / n
        while j < len(cum) - 2 and cum[j + 1] < target:
            j += 1
        seg = cum[j + 1] - cum[j]
        if seg <= 1e-12:
            out.append(points[j])
            continue
        t = min(1.0, max(0.0, (target - cum[j]) / seg))
        x0, y0 = points[j]
        x1, y1 = points[j + 1]
        pt = (x0 + (x1 - x0) * t, y0 + (y1 - y0) * t)
        if out and abs(pt[0] - out[-1][0]) < 0.005 and abs(pt[1] - out[-1][1]) < 0.005:
            continue
        out.append(pt)
    if len(out) < 2:
        return [points[0], points[-1]]
    out[-1] = points[-1]
    return out


def _tremor(points: Sequence[Tuple[float, float]], amplitude: float,
            rng: random.Random, wavelength: float = 11.0) -> List[Tuple[float, float]]:
    if amplitude <= 0 or len(points) < 2:
        return list(points)
    ph1 = rng.uniform(0.0, math.tau)
    ph2 = rng.uniform(0.0, math.tau)
    w1 = math.tau / (wavelength * rng.uniform(0.8, 1.25))
    w2 = w1 * rng.uniform(1.6, 2.2)
    out: List[Tuple[float, float]] = []
    s = 0.0
    for i, (x, y) in enumerate(points):
        if i:
            s += math.hypot(x - points[i - 1][0], y - points[i - 1][1])
        dx = amplitude * (math.sin(w1 * s + ph1) + 0.45 * math.sin(w2 * s + ph2))
        dy = amplitude * (math.cos(w1 * s + ph2) + 0.45 * math.sin(w2 * s + ph1))
        out.append((x + dx, y + dy))
    return out


def _clamp(value: float, lo: float, hi: float) -> float:
    return lo if value < lo else hi if value > hi else value


# --------------------------------------------------------------------------- #
# Inkpen: synthetic hand
# --------------------------------------------------------------------------- #


@dataclass(frozen=True)
class Ink:
    """One finished pen stroke: points (with relative ms), start time, brush."""

    points: Tuple[Pt, ...]
    started: int
    brush: Brush

    @property
    def end_ms(self) -> int:
        return self.started + self.points[-1].ms


class Inkpen:
    """Seeded synthetic hand writing in page coordinates."""

    def __init__(self, seed: int = BASE_SEED, start_ms: Optional[int] = None) -> None:
        self.rng = random.Random(seed)
        self.clock = BASE_TIME_MS if start_ms is None else int(start_ms)

    # -- internals -------------------------------------------------------- #

    def _pen_up(self, lo: int = 60, hi: int = 130) -> None:
        self.clock += self.rng.randint(lo, hi)

    def _make_ink(
        self,
        xy: Sequence[Tuple[float, float]],
        brush: Brush,
        *,
        speed: Tuple[float, float] = (0.085, 0.135),
        pressure: Optional[float] = None,
        tilt_range: Tuple[float, float] = (0.16, 0.42),
        flavor: str = "pen",
        min_ms: float = 16.0,
    ) -> Ink:
        started = self.clock
        pts_xy = list(xy)
        if not pts_xy:
            raise ValueError("empty stroke geometry")
        cum = [0.0]
        for i in range(1, len(pts_xy)):
            dx = pts_xy[i][0] - pts_xy[i - 1][0]
            dy = pts_xy[i][1] - pts_xy[i - 1][1]
            cum.append(cum[-1] + math.hypot(dx, dy))
        total = cum[-1]
        pt_per_ms = self.rng.uniform(*speed)
        duration = max(min_ms, total / max(pt_per_ms, 1e-3) + 10.0)
        base_p = self.rng.uniform(0.58, 0.76) if pressure is None else float(pressure)
        base_t = self.rng.uniform(*tilt_range)
        ph = self.rng.uniform(0.0, math.tau)
        ph2 = self.rng.uniform(0.0, math.tau)
        points: List[Pt] = []
        last_ms = 0
        for i, (x, y) in enumerate(pts_xy):
            frac = cum[i] / total if total > 1e-9 else 0.0
            if flavor == "highlighter":
                p = base_p * (0.94 + 0.06 * math.sin(math.tau * frac + ph)) + 0.02 * math.sin(7.0 * frac + ph2)
                t = base_t * (0.85 + 0.15 * math.cos(math.tau * frac + ph))
            else:
                env = 0.55 + 0.55 * math.sin(math.pi * (0.08 + 0.84 * frac))
                p = base_p * env + 0.035 * math.sin(6.0 * frac + ph)
                t = base_t * (0.72 + 0.28 * math.sin(math.pi * frac)) + 0.04 * math.sin(5.0 * frac + ph2)
            pressure_q = round(_clamp(p, 0.05, 1.0), 2)
            tilt_q = round(_clamp(t, -1.0, 1.0), 2)
            ms = int(round(duration * frac))
            if i > 0 and ms <= last_ms:
                ms = last_ms + 1
            last_ms = ms
            xr = round(_clamp(x, 0.0, PAGE_W), 2)
            yr = round(_clamp(y, 0.0, PAGE_H), 2)
            points.append(Pt(xr, yr, pressure_q, tilt_q, ms))
        self.clock = started + points[-1].ms
        return Ink(tuple(points), started, brush)

    # -- handwriting ------------------------------------------------------ #

    def write(
        self,
        text: str,
        x: float,
        baseline: float,
        size: float = 20.0,
        brush: Optional[Brush] = None,
        *,
        slant: float = 0.12,
        tracking: float = 0.03,
    ) -> List[Ink]:
        """Write one handwritten line starting at x, baseline y (page points)."""
        if brush is None:
            brush = Brush(Tool.PEN, INK_BLACK, 1.2)
        inks: List[Ink] = []
        cursor = float(x)
        step = max(1.15, min(2.0, size * 0.085))
        for index, ch in enumerate(text):
            if ch == " ":
                cursor += size * 0.34 * self.rng.uniform(0.85, 1.15)
                continue
            if ch == "\n":
                raise ValueError("write() handles one line; call it per line")
            glyph = GLYPHS.get(ch)
            if glyph is None:
                alias = ALIASES.get(ch)
                if alias is not None:
                    glyph = GLYPHS.get(alias)
            if glyph is None:
                raise ValueError(f"unsupported character {ch!r} at index {index}")
            advance, strokes = glyph
            g_scale = self.rng.uniform(0.96, 1.04)
            g_rot = self.rng.uniform(-0.03, 0.03)
            g_dx = self.rng.uniform(-0.015, 0.015) * size
            g_dy = self.rng.uniform(-0.02, 0.02) * size
            g_slant = slant + self.rng.uniform(-0.02, 0.02)
            cos_r = math.cos(g_rot)
            sin_r = math.sin(g_rot)
            for ctrl in strokes:
                pts_pt: List[Tuple[float, float]] = []
                for gx, gy in ctrl:
                    tx = gx + g_slant * (0.95 - gy)
                    rx = tx - advance / 2.0
                    ry = gy - 0.55
                    rx, ry = rx * cos_r - ry * sin_r, rx * sin_r + ry * cos_r
                    px = cursor + (rx + advance / 2.0) * size * g_scale + g_dx
                    py = baseline + (ry + 0.55 - 1.0) * size * g_scale + g_dy
                    pts_pt.append((px, py))
                smooth = _chaikin(pts_pt, 2)
                sampled = _resample(smooth, step)
                sampled = _tremor(sampled, size * 0.012, self.rng)
                inks.append(self._make_ink(sampled, brush))
                self._pen_up(60, 130)
            cursor += (advance + tracking) * size * g_scale
        return inks

    # -- shapes ----------------------------------------------------------- #

    def circle(
        self,
        left: float,
        top: float,
        right: float,
        bottom: float,
        brush: Optional[Brush] = None,
        *,
        overlap: float = 0.34,
        speed: Tuple[float, float] = (0.095, 0.14),
    ) -> Ink:
        """Hand-drawn loop around the box (slight overshoot, radius wobble)."""
        if brush is None:
            brush = Brush(Tool.PEN, INK_BLACK, 1.3)
        cx = (left + right) / 2.0
        cy = (top + bottom) / 2.0
        rx = max(1.0, (right - left) / 2.0)
        ry = max(1.0, (bottom - top) / 2.0)
        start = -math.pi / 2 + self.rng.uniform(-0.22, 0.22)
        turns = 1.0 + overlap / math.tau + self.rng.uniform(-0.02, 0.02)
        phase = self.rng.uniform(0.0, math.tau)
        n = 16
        ctrl: List[Tuple[float, float]] = []
        for k in range(n + 1):
            a = start + math.tau * turns * k / n
            rmod = 1.0 + 0.035 * math.sin(2.0 * a + phase) + self.rng.uniform(-0.008, 0.008)
            ctrl.append((cx + rx * rmod * math.cos(a), cy + ry * rmod * math.sin(a)))
        smooth = _chaikin(ctrl, 1)
        sampled = _resample(smooth, 2.2)
        sampled = _tremor(sampled, 0.22, self.rng)
        return self._make_ink(sampled, brush, speed=speed)

    def highlight(
        self,
        left: float,
        top: float,
        right: float,
        bottom: float,
        brush: Optional[Brush] = None,
        *,
        passes: int = 1,
        speed: Tuple[float, float] = (0.32, 0.5),
    ) -> List[Ink]:
        """Highlighter swipe(s) across the box."""
        if brush is None:
            brush = Brush(Tool.HIGHLIGHTER, HIGHLIGHT_YELLOW, 10.0)
        inks: List[Ink] = []
        height = max(1.0, bottom - top)
        width = right - left
        for k in range(max(1, passes)):
            frac = 0.5 if passes <= 1 else 0.38 + 0.24 * k / max(1, passes - 1)
            y0 = top + height * frac + self.rng.uniform(-0.06, 0.06) * height
            slope = self.rng.uniform(-0.02, 0.035) * abs(width)
            ctrl = [
                (left, y0),
                (left + width * 0.33, y0 + slope * 0.3 + self.rng.uniform(-1.2, 1.2)),
                (left + width * 0.66, y0 + slope * 0.65 + self.rng.uniform(-1.2, 1.2)),
                (right, y0 + slope),
            ]
            smooth = _chaikin(ctrl, 1)
            sampled = _resample(smooth, 3.0)
            sampled = _tremor(sampled, 0.35, self.rng)
            inks.append(
                self._make_ink(
                    sampled,
                    brush,
                    speed=speed,
                    pressure=0.46,
                    tilt_range=(0.25, 0.40),
                    flavor="highlighter",
                    min_ms=40.0,
                )
            )
            if k + 1 < passes:
                self._pen_up(120, 240)
        return inks

    def underline(self, left: float, right: float, y: float,
                  brush: Optional[Brush] = None) -> Ink:
        if brush is None:
            brush = Brush(Tool.PEN, INK_BLACK, 1.2)
        slope = self.rng.uniform(-0.008, 0.02) * (right - left)
        ctrl = [
            (left, y),
            ((left + right) / 2.0, y + slope * 0.5 + self.rng.uniform(0.5, 1.5)),
            (right, y + slope),
        ]
        smooth = _chaikin(ctrl, 2)
        sampled = _resample(smooth, 1.8)
        sampled = _tremor(sampled, 0.18, self.rng)
        return self._make_ink(sampled, brush)

    def arrow(
        self,
        x0: float,
        y0: float,
        x1: float,
        y1: float,
        brush: Optional[Brush] = None,
        *,
        curve: float = 0.14,
        head: float = 9.0,
    ) -> List[Ink]:
        """Arrow from tail to tip; returns shaft then two head strokes."""
        if brush is None:
            brush = Brush(Tool.PEN, INK_BLACK, 1.2)
        dx, dy = x1 - x0, y1 - y0
        length = math.hypot(dx, dy)
        if length < 1e-6:
            raise ValueError("arrow needs two distinct endpoints")
        ux, uy = dx / length, dy / length
        px, py = -uy, ux
        bend = curve * length * self.rng.uniform(0.7, 1.3)
        ctrl = [
            (x0, y0),
            (x0 + dx * 0.28 + px * bend * 0.75, y0 + dy * 0.28 + py * bend * 0.75),
            ((x0 + x1) / 2.0 + px * bend, (y0 + y1) / 2.0 + py * bend),
            (x1 - dx * 0.14 + px * bend * 0.35, y1 - dy * 0.14 + py * bend * 0.35),
            (x1, y1),
        ]
        shaft = _resample(_chaikin(ctrl, 2), 2.0)
        shaft = _tremor(shaft, 0.2, self.rng)
        inks = [self._make_ink(shaft, brush, speed=(0.09, 0.13))]
        self._pen_up(40, 90)
        back_angle = math.atan2(-uy, -ux)
        spread = math.radians(28.0 + self.rng.uniform(-4.0, 4.0))
        wing_len = head * self.rng.uniform(0.85, 1.1)
        for i, sign in enumerate((-1, 1)):
            wa = back_angle + sign * spread
            wing = (x1 + wing_len * math.cos(wa), y1 + wing_len * math.sin(wa))
            seg = _resample(_chaikin([(x1, y1), wing], 1), 1.7)
            seg = _tremor(seg, 0.12, self.rng)
            inks.append(self._make_ink(seg, brush, speed=(0.07, 0.11), min_ms=18.0))
            if i == 0:
                self._pen_up(25, 55)
        return inks

    def check(self, x: float, y: float, size: float,
              brush: Optional[Brush] = None) -> Ink:
        if brush is None:
            brush = Brush(Tool.PEN, INK_BLACK, 1.3)
        ctrl = [(x, y), (x + 0.34 * size, y + 0.32 * size), (x + size, y - 0.52 * size)]
        smooth = _chaikin(ctrl, 1)
        sampled = _resample(smooth, max(1.2, size * 0.08))
        sampled = _tremor(sampled, 0.15, self.rng)
        return self._make_ink(sampled, brush)

    def cross(self, left: float, top: float, right: float, bottom: float,
              brush: Optional[Brush] = None) -> List[Ink]:
        if brush is None:
            brush = Brush(Tool.PEN, INK_RED, 1.3)
        ox = (right - left) * 0.06
        oy = (bottom - top) * 0.06
        pairs = [
            [(left - ox, top - oy), (right + ox, bottom + oy)],
            [(right + ox, top - oy), (left - ox, bottom + oy)],
        ]
        inks: List[Ink] = []
        for i, ctrl in enumerate(pairs):
            sampled = _resample(_chaikin(ctrl, 1), 2.0)
            sampled = _tremor(sampled, 0.2, self.rng)
            inks.append(self._make_ink(sampled, brush, speed=(0.08, 0.12)))
            if i == 0:
                self._pen_up(50, 110)
        return inks

    def scribble(self, left: float, top: float, right: float, bottom: float,
                 brush: Optional[Brush] = None, *, loops: int = 5) -> List[Ink]:
        """Chaotic rough-working loops that stay near the box."""
        if brush is None:
            brush = Brush(Tool.PEN, INK_BLUE, 1.1)
        width = max(2.0, right - left)
        height = max(2.0, bottom - top)
        phase = self.rng.uniform(0.0, math.tau)
        n_ctrl = 5 + max(1, loops) * 2
        ctrl: List[Tuple[float, float]] = []
        for i in range(n_ctrl + 1):
            u = i / n_ctrl
            ang = u * loops * math.tau + phase
            px = left + width * (0.5 + 0.38 * math.sin(ang) * (0.75 + 0.25 * math.sin(ang * 0.5 + phase)))
            py = top + height * (0.5 + 0.42 * math.sin(ang * 0.5 + phase * 1.7))
            ctrl.append((_clamp(px, left, right), _clamp(py, top, bottom)))
        smooth = _chaikin(ctrl, 2)
        sampled = _resample(smooth, 1.8)
        sampled = _tremor(sampled, 0.3, self.rng)
        return [self._make_ink(sampled, brush, speed=(0.11, 0.19))]

    def dot(self, x: float, y: float, brush: Optional[Brush] = None) -> Ink:
        if brush is None:
            brush = Brush(Tool.PEN, INK_BLACK, 1.4)
        seg = [(x, y), (x + self.rng.uniform(0.2, 0.8), y + self.rng.uniform(0.2, 0.8))]
        return self._make_ink(seg, brush, speed=(0.05, 0.08), pressure=0.72, min_ms=14.0)


# --------------------------------------------------------------------------- #
# PageBuilder: turns inks/objects into Edit transactions with stable ids
# --------------------------------------------------------------------------- #


class PageBuilder:
    """Accumulates replayable ``Edit`` records for one page."""

    def __init__(self, start_time: int = BASE_TIME_MS) -> None:
        self.edits: List[Edit] = []
        self.page = Page()
        self.last_time = int(start_time)
        self._seq = {"s": 0, "o": 0, "a": 0}
        self._qa_reserved: set[str] = set()
        self._qa_committed: set[str] = set()

    # -- ids / time ------------------------------------------------------- #

    def _new_id(self, kind: str) -> str:
        self._seq[kind] += 1
        return f"{kind}{self._seq[kind]:04d}"

    def reserve_qa(self) -> str:
        qa_id = self._new_id("a")
        self._qa_reserved.add(qa_id)
        return qa_id

    def _commit(self, edit: Edit) -> None:
        self.edits.append(edit)
        self.page = self.page.apply(edit)
        self.last_time = max(self.last_time, edit.time)

    def _time_after(self, gap: int, time: Optional[int]) -> int:
        return self.last_time + gap if time is None else int(time)

    # -- content ---------------------------------------------------------- #

    def add_ink(
        self,
        ink: Ink,
        *,
        author: Author = Author.USER,
        side: Side = Side.FRONT,
        qa: str = "",
        kept: bool = True,
        line: str = "",
        action: str = "edit",
        time: Optional[int] = None,
    ) -> Stroke:
        stroke = Stroke(
            id=self._new_id("s"),
            points=ink.points,
            brush=ink.brush,
            started=ink.started,
            author=Author(author),
            side=Side(side),
            qa=qa,
            kept=kept,
            line=line,
        )
        edit_time = ink.end_ms if time is None else int(time)
        self._commit(Edit(put=(stroke,), action=action, time=edit_time))
        return stroke

    def add_inks(self, inks: Iterable[Ink], **kwargs: Any) -> List[Stroke]:
        return [self.add_ink(ink, **kwargs) for ink in inks]

    def add_obj(
        self,
        kind: str,
        box: Box,
        body: str,
        *,
        author: Author = Author.USER,
        side: Side = Side.FRONT,
        qa: str = "",
        kept: bool = True,
        seam: Optional[float] = None,
        folded: bool = False,
        source: str = "",
        action: str = "edit",
        time: Optional[int] = None,
    ) -> Obj:
        obj = Obj(
            id=self._new_id("o"),
            kind=str(kind),
            box=box,
            body=str(body),
            author=Author(author),
            side=Side(side),
            qa=qa,
            kept=kept,
            seam=seam,
            folded=folded,
            source=source,
        )
        self._commit(Edit(put=(obj,), action=action, time=self._time_after(350, time)))
        return obj

    def remove(self, ids: Iterable[str], *, action: str = "erase", time: Optional[int] = None) -> Edit:
        id_tuple = tuple(str(i) for i in ids)
        if not id_tuple:
            raise ValueError("remove requires at least one id")
        edit = Edit(remove=id_tuple, action=action, time=self._time_after(260, time))
        self._commit(edit)
        return edit

    def promote(
        self,
        items: Iterable[Item],
        *,
        color: Optional[int] = None,
        kept: bool = True,
        action: str = "keep",
        time: Optional[int] = None,
    ) -> List[Item]:
        """Replace items by same id (e.g. temporary answer becomes kept)."""
        replacements: List[Item] = []
        for item in items:
            if isinstance(item, Stroke):
                brush = item.brush if color is None else Brush(item.brush.tool, color, item.brush.width)
                replacements.append(
                    Stroke(
                        id=item.id,
                        points=item.points,
                        brush=brush,
                        started=item.started,
                        author=item.author,
                        side=item.side,
                        qa=item.qa,
                        kept=kept,
                        line=item.line,
                    )
                )
            elif isinstance(item, Obj):
                replacements.append(
                    Obj(
                        id=item.id,
                        kind=item.kind,
                        box=item.box,
                        body=item.body,
                        author=item.author,
                        side=item.side,
                        qa=item.qa,
                        kept=kept,
                        seam=item.seam,
                        folded=item.folded,
                        source=item.source,
                    )
                )
            else:
                raise TypeError(f"not an Item: {item!r}")
        edit = Edit(put=tuple(replacements), action=action, time=self._time_after(520, time))
        self._commit(edit)
        return replacements

    def commit_answer(
        self,
        qa_id: str,
        target: str,
        calls: str,
        *,
        action: str = "ask",
        time: Optional[int] = None,
    ) -> QA:
        if qa_id not in self._qa_reserved:
            raise ValueError(f"QA id was not reserved: {qa_id!r}")
        if qa_id in self._qa_committed:
            raise ValueError(f"QA id already committed: {qa_id!r}")
        if not target:
            raise ValueError("QA target must not be empty")
        qa = QA(id=qa_id, target=str(target), calls=str(calls))
        self._commit(Edit(answer=qa, action=action, time=self._time_after(650, time)))
        self._qa_committed.add(qa_id)
        return qa


# --------------------------------------------------------------------------- #
# Presets
# --------------------------------------------------------------------------- #


def _calls(operations: Sequence[Mapping[str, Any]]) -> str:
    return json.dumps(list(operations), ensure_ascii=False, separators=(",", ":"))


def _resume(pen: Inkpen, builder: PageBuilder, gap: int = 180) -> None:
    """Advance the pen clock so following ink starts after builder activity."""
    pen.clock = max(pen.clock, builder.last_time + gap)


def _bbox_of(items: Sequence[Item]) -> Box:
    box = items[0].box
    for item in items[1:]:
        box = box.union(item.box)
    return box


def preset_derivation(seed: int = BASE_SEED) -> List[Edit]:
    """Front page: user derivation, a question circle, AI green answer + Q&A."""
    pen = Inkpen(seed)
    b = PageBuilder(pen.clock)
    black = Brush(Tool.PEN, INK_BLACK, 1.25)
    thin = Brush(Tool.PEN, INK_BLACK, 1.05)
    green = Brush(Tool.PEN, AI_GREEN, 1.35)

    b.add_inks(pen.write("x + 2 = 5", 64, 168, 21, black), line="l0001")
    s2 = b.add_inks(pen.write("x = 5 - 2", 64, 224, 21, black), line="l0002")
    s3 = b.add_inks(pen.write("x = 3", 64, 280, 21, black), line="l0003")
    box2 = _bbox_of(s2)
    box3 = _bbox_of(s3)

    b.add_ink(pen.underline(box3.left - 3, box3.right + 6, box3.bottom + 7, thin))

    pad = 9.0
    b.add_ink(pen.circle(box2.left - pad, box2.top - pad, box2.right + pad, box2.bottom + pad, thin))

    # user pauses (~0.6 s) then asks
    _resume(pen, b, 620)
    qa_id = b.reserve_qa()
    b.add_ink(
        pen.circle(box2.left - pad - 2, box2.top - pad - 1, box2.right + pad - 3, box2.bottom + pad + 2, green),
        author=Author.AI,
        qa=qa_id,
        kept=True,
    )
    _resume(pen, b, 120)
    answer_inks = pen.write("5 - 2 = 3", box2.right + 26, 224, 20, green)
    answer_strokes = b.add_inks(answer_inks, author=Author.AI, qa=qa_id, kept=True)
    long_obj = b.add_obj(
        "text",
        Box(64, 420, 500, 476),
        "把 2 移到等號右邊要變號：5 - 2 = 3，所以 x = 3。",
        author=Author.AI,
        qa=qa_id,
        kept=True,
        seam=420.0,
    )
    b.commit_answer(
        qa_id,
        s2[0].id,
        _calls(
            [
                {"name": "mark", "arguments": {"shape": "circle", "id": s2[0].id}},
                {"name": "write", "arguments": {"kind": "stroke", "text": "5 - 2 = 3", "id": answer_strokes[0].id}},
                {"name": "write", "arguments": {"kind": "text", "id": long_obj.id, "seam": 420.0}},
            ]
        ),
    )
    return b.edits


def preset_draft(seed: int = BASE_SEED) -> List[Edit]:
    """Front notes plus back-side rough draft, an erase, undo and a temp AI answer."""
    pen = Inkpen(seed)
    b = PageBuilder(pen.clock)
    black = Brush(Tool.PEN, INK_BLACK, 1.2)
    blue = Brush(Tool.PEN, INK_BLUE, 1.15)
    red = Brush(Tool.PEN, INK_RED, 1.15)
    temp = Brush(Tool.PEN, AI_GREEN_TEMP, 1.3)

    b.add_inks(pen.write("Notes", 64, 118, 26, black), line="l0001")
    formula = b.add_obj("formula", Box(64, 128, 384, 176), "a^2 + b^2 = c^2", author=Author.USER)
    _resume(pen, b, 220)
    b.add_inks(pen.write("3^2 + 4^2 = c^2", 64, 230, 21, black), line="l0002")
    _resume(pen, b, 140)
    s3 = b.add_inks(pen.write("c = 5", 64, 286, 21, black), line="l0003")
    box3 = _bbox_of(s3)
    b.add_ink(pen.check(box3.right + 18, box3.top + 8, 17, blue))

    # scratch on the front, then undo removes it (undo is another transaction)
    _resume(pen, b, 260)
    scratch = b.add_inks(pen.write("h = ?", 64, 344, 20, blue), line="l0004")
    b.remove([s.id for s in scratch], action="undo", time=b.last_time + 260)

    # back-side rough work (never exported or sent)
    _resume(pen, b, 500)
    b.add_inks(pen.write("rough", 64, 160, 22, blue), side=Side.BACK, line="l0005")
    _resume(pen, b, 140)
    b.add_inks(pen.write("9 + 16 = 25", 64, 214, 20, blue), side=Side.BACK, line="l0006")
    _resume(pen, b, 150)
    wrong = b.add_inks(pen.write("c = 6", 64, 268, 20, red), side=Side.BACK, line="l0007")
    b.add_inks(pen.scribble(360, 130, 520, 240, blue), side=Side.BACK)
    b.remove([s.id for s in wrong], action="erase", time=b.last_time + 400)

    # temporary AI answer on the front (stored, kept=False, excluded from export)
    _resume(pen, b, 700)
    qa_id = b.reserve_qa()
    temp_circle = b.add_ink(
        pen.circle(formula.box.left - 8, formula.box.top - 8, formula.box.right + 8, formula.box.bottom + 8, temp),
        author=Author.AI,
        qa=qa_id,
        kept=False,
    )
    _resume(pen, b, 120)
    temp_strokes = b.add_inks(
        pen.write("c = 5", formula.box.right + 22, 160, 19, temp),
        author=Author.AI,
        qa=qa_id,
        kept=False,
    )
    temp_obj = b.add_obj(
        "text",
        Box(64, 430, 480, 480),
        "勾股定理：c 是斜邊，3-4-5 是勾股數。",
        author=Author.AI,
        qa=qa_id,
        kept=False,
        seam=430.0,
    )
    b.commit_answer(
        qa_id,
        formula.id,
        _calls(
            [
                {"name": "mark", "arguments": {"shape": "circle", "id": temp_circle.id}},
                {"name": "write", "arguments": {"kind": "stroke", "text": "c = 5", "id": temp_strokes[0].id}},
                {"name": "write", "arguments": {"kind": "text", "id": temp_obj.id, "seam": 430.0}},
            ]
        ),
    )
    return b.edits


def preset_notes(seed: int = BASE_SEED) -> List[Edit]:
    """Objects (text/formula/image), highlighter, red cross + erase, temp->kept."""
    pen = Inkpen(seed)
    b = PageBuilder(pen.clock)
    black = Brush(Tool.PEN, INK_BLACK, 1.2)
    red = Brush(Tool.PEN, INK_RED, 1.2)
    green = Brush(Tool.PEN, AI_GREEN, 1.35)
    temp = Brush(Tool.PEN, AI_GREEN_TEMP, 1.3)
    hl = Brush(Tool.HIGHLIGHTER, HIGHLIGHT_YELLOW, 10.0)

    b.add_obj("text", Box(56, 70, 360, 102), "第 3 章 光的折射", author=Author.USER)
    formula = b.add_obj(
        "formula",
        Box(96, 118, 430, 176),
        "n_1 \\sin\\theta_1 = n_2 \\sin\\theta_2",
        author=Author.USER,
    )
    _resume(pen, b, 180)
    b.add_inks(pen.highlight(90, 140, 436, 164, hl))

    _resume(pen, b, 240)
    b.add_inks(pen.write("n1 = 1.0", 64, 224, 20, black), line="l0001")
    _resume(pen, b, 130)
    l2 = b.add_inks(pen.write("n2 = 1.5", 64, 272, 20, black), line="l0002")
    l2box = _bbox_of(l2)
    b.add_inks(pen.arrow(l2box.right + 14, l2box.top + 6, formula.box.cx, formula.box.bottom + 10, black, curve=0.16))

    # wrong step, red cross, erase, then corrected step
    _resume(pen, b, 260)
    wrong = b.add_inks(pen.write("n1 = 1.5", 64, 328, 20, red), line="l0003")
    wbox = _bbox_of(wrong)
    cross_inks = pen.cross(wbox.left - 4, wbox.top - 3, wbox.right + 4, wbox.bottom + 3, red)
    cross_strokes = b.add_inks(cross_inks)
    b.remove([s.id for s in wrong] + [s.id for s in cross_strokes], action="erase", time=b.last_time + 420)
    _resume(pen, b, 320)
    b.add_inks(pen.write("n1 = 1.0", 64, 328, 20, black), line="l0003")
    b.add_obj("image", Box(360, 240, 540, 384), "lens.png", author=Author.USER)

    # user circles the formula and asks (kept answer)
    _resume(pen, b, 600)
    pad = 9.0
    b.add_ink(
        pen.circle(formula.box.left - pad, formula.box.top - pad, formula.box.right + pad, formula.box.bottom + pad, black)
    )
    qa1 = b.reserve_qa()
    _resume(pen, b, 560)
    b.add_ink(
        pen.circle(
            formula.box.left - pad - 1,
            formula.box.top - pad,
            formula.box.right + pad - 2,
            formula.box.bottom + pad + 1,
            green,
        ),
        author=Author.AI,
        qa=qa1,
        kept=True,
    )
    _resume(pen, b, 140)
    b.add_inks(pen.write("n_1 < n_2", formula.box.left, 436, 20, green), author=Author.AI, qa=qa1, kept=True)
    ans_obj = b.add_obj(
        "text",
        Box(64, 470, 520, 540),
        "玻璃的折射率比空氣大，所以光從空氣進入玻璃時偏向法線。",
        author=Author.AI,
        qa=qa1,
        kept=True,
        seam=470.0,
    )
    b.commit_answer(
        qa1,
        formula.id,
        _calls(
            [
                {"name": "mark", "arguments": {"shape": "circle", "id": formula.id}},
                {"name": "write", "arguments": {"kind": "stroke", "text": "n_1 < n_2"}},
                {"name": "write", "arguments": {"kind": "text", "id": ans_obj.id, "seam": 470.0}},
            ]
        ),
    )

    # second question: temporary answer, then user taps keep (same ids replaced)
    _resume(pen, b, 900)
    qst = b.add_inks(pen.write("n2 = ?", 64, 600, 20, black), line="l0004")
    qbox = _bbox_of(qst)
    qa2 = b.reserve_qa()
    _resume(pen, b, 540)
    temp_circle = b.add_ink(
        pen.circle(qbox.left - 8, qbox.top - 8, qbox.right + 8, qbox.bottom + 8, temp),
        author=Author.AI,
        qa=qa2,
        kept=False,
    )
    _resume(pen, b, 120)
    temp_strokes = b.add_inks(
        pen.write("1.5", qbox.right + 24, 600, 20, temp),
        author=Author.AI,
        qa=qa2,
        kept=False,
    )
    b.commit_answer(
        qa2,
        qst[0].id,
        _calls(
            [
                {"name": "mark", "arguments": {"shape": "circle", "id": qst[0].id}},
                {"name": "write", "arguments": {"kind": "stroke", "text": "1.5"}},
            ]
        ),
    )
    b.promote([temp_circle] + temp_strokes, color=AI_GREEN, kept=True)
    return b.edits


_DENSE_PHRASES = [
    "x + y = 12",
    "2x - 3 = 7",
    "a^2 + b^2 = c^2",
    "f(x) = x^2 + 1",
    "sin x = cos y",
    "x = 5",
    "y = 2x + 3",
    "(a + b)^2 = a^2 + 2ab + b^2",
    "x + 2 = 5",
    "3y - 4 = 8",
    "dx / dy = 2x + 1",
    "x = 3",
    "a + b = c",
    "x^2 = 9",
]


def preset_dense(seed: int = BASE_SEED) -> List[Edit]:
    """Dense two-column page of handwriting for load / redraw checks."""
    pen = Inkpen(seed)
    b = PageBuilder(pen.clock)
    black = Brush(Tool.PEN, INK_BLACK, 1.1)
    blue = Brush(Tool.PEN, INK_BLUE, 1.05)
    red = Brush(Tool.PEN, INK_RED, 1.05)
    hl = Brush(Tool.HIGHLIGHTER, HIGHLIGHT_YELLOW, 9.5)

    rows = 14
    columns = [46.0, 314.0]
    line_seq = 0
    for row in range(rows):
        baseline = 96 + row * 44
        for col, x in enumerate(columns):
            phrase = _DENSE_PHRASES[(row * 2 + col) % len(_DENSE_PHRASES)]
            if row % 5 == 3:
                brush = red
            elif row % 3 == 1 and col == 1:
                brush = blue
            else:
                brush = black
            line_seq += 1
            b.add_inks(pen.write(phrase, x, baseline, 19, brush), line=f"l{line_seq:04d}")
            _resume(pen, b, 90)
    # mark a few rows with the highlighter
    for row in (2, 8):
        y = 96 + row * 44
        b.add_inks(pen.highlight(42, y - 24, 548, y - 6, hl))
        _resume(pen, b, 200)
    # rough scribbles at the bottom
    _resume(pen, b, 260)
    b.add_inks(pen.scribble(48, 736, 250, 818, blue, loops=4))
    _resume(pen, b, 180)
    b.add_inks(pen.scribble(320, 736, 540, 818, red, loops=5))
    return b.edits


PRESETS: Dict[str, Callable[[int], List[Edit]]] = {
    "derivation": preset_derivation,
    "draft": preset_draft,
    "notes": preset_notes,
    "dense": preset_dense,
}
PRESET_NAMES = tuple(PRESETS)


def build_preset(name: str, seed: int = BASE_SEED) -> List[Edit]:
    try:
        builder = PRESETS[name]
    except KeyError:
        raise ValueError(f"unknown preset {name!r}; choose from {', '.join(PRESET_NAMES)}") from None
    return builder(seed)
