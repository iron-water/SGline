"""Synthetic SGP fixtures for the verifier's own regression tests.

Built with :mod:`sgpcheck.wire`'s encoder; they mirror the *semantics* of
the saved page-log evidence (``out/paper``) and the 20-round stress evidence
(``out/stress``) so the checkers can be exercised without touching real
evidence files.
"""

from __future__ import annotations

import json
from dataclasses import replace
from pathlib import Path
from typing import Dict, List, Sequence, Tuple

from sgpcheck import wire
from sgpcheck.wire import AI, BACK, FRONT, PEN, USER, Edit, Obj, Point, QA, Stroke


def argb(value: int) -> int:
    """0xAARRGGBB literal to the signed 32-bit value stored in the log."""
    return value - 0x100000000 if value >= 0x80000000 else value


BLACK = argb(0xFF232323)
GREEN = argb(0xFF00725A)
BLUE = argb(0xFF1D4ED8)
HIGHLIGHT = argb(0x66FFC83D)

SHORT_ANSWER = "可以交換：用控制收斂即可，不必一致收斂。"
LONG_ANSWER = (
    "對 fₙ(x) = xⁿ（0 ≤ x ≤ 1），|fₙ| ≤ 1，且逐點極限 f 在 x < 1 時為 0、在 x = 1 時為 1。"
    "由控制收斂定理，lim ∫₀¹ xⁿ dx = ∫₀¹ f dx = 0；這裡交換極限與積分不必一致收斂。"
)
FORMULA = "\\int_0^1 x^n\\,dx = \\frac{1}{n+1} \\longrightarrow 0"


def pt(x: float, y: float, ms: int, pressure: float = 0.5, tilt: float = 0.0) -> Point:
    return Point(x, y, pressure, tilt, ms)


def line_points(count: int, x0: float = 70.0, y0: float = 142.0) -> Tuple[Point, ...]:
    return tuple(pt(x0 + i * 9.0, y0 + i * 3.5, i * 25) for i in range(count))


def stroke(
    item_id: str,
    points: Sequence[Point],
    *,
    author: int = USER,
    side: int = FRONT,
    qa: str = "",
    kept: bool = True,
    started: int = 1_797_905_441_433,
    tool: int = PEN,
    color: int = BLACK,
    width: float = 1.6,
    line: str = "",
) -> Stroke:
    return Stroke(item_id, author, side, qa, kept, started, tool, color, width, line, tuple(points))


def obj(
    item_id: str,
    kind: str = "text",
    *,
    body: str = "",
    left: float = 10.0,
    top: float = 10.0,
    right: float = 100.0,
    bottom: float = 40.0,
    author: int = AI,
    side: int = FRONT,
    qa: str = "",
    kept: bool = True,
    seam: float | None = None,
    folded: bool = False,
    source: str = "",
) -> Obj:
    return Obj(item_id, author, side, qa, kept, kind, left, top, right, bottom, body, seam, folded, source)


def edit(action: str, time: int, put: Sequence[wire.Item] = (), remove: Sequence[str] = (), answer: QA | None = None) -> Edit:
    return Edit(action, time, tuple(put), tuple(remove), answer)


def calls(effect_id: str, name: str, arguments: Dict[str, object]) -> str:
    return json.dumps(
        [{"type": "apply", "req": 1, "id": effect_id, "name": name, "arguments": arguments, "page": 1}],
        ensure_ascii=False,
    )


# --------------------------------------------------------------------------- #
# out/paper evidence
# --------------------------------------------------------------------------- #

T0 = 1_797_905_441_603


def paper_edits() -> Tuple[List[Edit], List[Edit], Edit, Edit, Edit]:
    """(ink frames, answer frames, keep, fold, insert) mirroring the recorded flow."""
    s1 = stroke("S1", line_points(6), started=T0 - 170, line="L2")
    s3 = stroke("S3", line_points(2, x0=154.0), started=T0 + 176, line="L2")
    ink = [edit("ink", T0, [s1]), edit("ink", T0 + 651, [s3])]

    mark = stroke(
        "S5",
        line_points(33, x0=100.0, y0=150.0),
        author=AI,
        color=GREEN,
        width=1.8,
        kept=False,
        qa="Q1",
        started=T0 + 4_400,
    )
    short = obj(
        "T6",
        body=SHORT_ANSWER,
        left=215.0,
        top=142.0,
        right=511.0,
        bottom=194.0,
        kept=False,
        qa="Q1",
    )
    long = obj(
        "T7",
        body=LONG_ANSWER,
        left=24.0,
        top=208.0,
        right=571.0,
        bottom=326.0,
        kept=False,
        qa="Q1",
        seam=196.0,
    )
    answers = [
        edit(
            "answer",
            T0 + 7_091,
            [mark],
            answer=QA("Q1:c0", "L2", calls("c0", "mark", {"target": "L2", "style": "circle"})),
        ),
        edit(
            "answer",
            T0 + 7_389,
            [short],
            answer=QA("Q1:c1", "L2", calls("c1", "write", {"near": "L2", "text": SHORT_ANSWER})),
        ),
        edit(
            "answer",
            T0 + 7_589,
            [long],
            answer=QA("Q1:c2", "L2", calls("c2", "write", {"near": "L2", "text": LONG_ANSWER})),
        ),
    ]
    keep = edit("keep", T0 + 13_033, [replace(mark, kept=True), replace(short, kept=True), replace(long, kept=True)])
    fold = edit("fold", T0 + 20_617, [replace(long, kept=True, folded=True)])
    insert = edit(
        "insert",
        T0 + 32_150,
        [
            obj(
                "F8",
                "formula",
                body=FORMULA,
                left=113.0,
                top=232.0,
                right=303.0,
                bottom=278.0,
                author=USER,
                kept=True,
            )
        ],
    )
    return ink, answers, keep, fold, insert


def back_stroke() -> Stroke:
    return stroke("S9", line_points(7, x0=90.0, y0=300.0), side=BACK, started=T0 + 42_400)


def paper_logs() -> Dict[str, bytes]:
    ink, answers, keep, fold, insert = paper_edits()
    paper = ink + answers + [keep, fold, insert]
    reopened = paper + [edit("ink", T0 + 43_345, [back_stroke()])]
    return {
        "ink.sgp": wire.build_log(ink),
        "paper.sgp": wire.build_log(paper),
        "reopened.sgp": wire.build_log(reopened),
    }


def write_paper(directory: Path, overrides: Dict[str, bytes] | None = None) -> Dict[str, bytes]:
    directory.mkdir(parents=True, exist_ok=True)
    logs = paper_logs()
    if overrides:
        logs.update(overrides)
    for name, data in logs.items():
        (directory / name).write_bytes(data)
    return logs


# --------------------------------------------------------------------------- #
# out/stress evidence
# --------------------------------------------------------------------------- #

STRESS_T0 = 1_797_906_000_000


def stress_edits(rounds: int = 20) -> List[Edit]:
    frames: List[Edit] = []
    for index in range(rounds):
        stroke_id = f"S{1 if index == 0 else index * 1_000_000 + 1}"
        x = 40.0 + (index % 5) * 90.0
        y = 80.0 + (index // 5) * 120.0
        points = tuple(pt(x + k * 6.0, y + k * 3.0, k * 40) for k in range(2 + index % 5))
        started = STRESS_T0 - 2_000 + index * 3_000
        frames.append(edit("ink", STRESS_T0 + index * 3_000, [stroke(stroke_id, points, started=started)]))
    return frames


def stress_entries(data: bytes) -> List[Dict[str, object]]:
    log = wire.parse(data)
    return [
        {"round": index + 1, "bytes": frame.end, "prefix": True, "reopened": True}
        for index, frame in enumerate(log.frames)
    ]


def write_stress(directory: Path, rounds: int = 20) -> Tuple[bytes, List[Dict[str, object]]]:
    directory.mkdir(parents=True, exist_ok=True)
    data = wire.build_log(stress_edits(rounds))
    entries = stress_entries(data)
    (directory / "after-20.sgp").write_bytes(data)
    (directory / "force-stop.json").write_text(json.dumps(entries, indent=2), encoding="utf-8")
    return data, entries
