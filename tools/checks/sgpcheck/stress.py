"""Stress evidence: ``out/stress/after-20.sgp`` tied to ``force-stop.json``.

The stress run writes one USER stroke per round, force-stops the app, and
records the page-log byte size after each round.  The verifier asserts, from
the file bytes alone:

* exactly 20 completed USER strokes, one per frame, all on the front;
* no truncatable tail and no trailing bytes;
* every frame unique (payload, CRC, stroke id, start time);
* the recorded round sizes are exactly the frame boundaries of the file, so
  round *i* appended exactly one frame and round 20 ends at the file size.
"""

from __future__ import annotations

import hashlib
import json
from pathlib import Path
from typing import Any, Dict, List, Optional

from . import wire
from .checks import Report, check_spec, verify_facts
from .crosscheck import crosscheck_file
from .evidence import single_stroke_frame
from .replay import exportable, is_green, replay, scene_stats
from .wire import FRONT, PEN, USER, Log, Stroke

ROUNDS = 20

EXPECTED_SCENE = {
    "items": ROUNDS,
    "strokes": ROUNDS,
    "objects": 0,
    "user": ROUNDS,
    "ai": 0,
    "front": ROUNDS,
    "back": 0,
    "kept": ROUNDS,
    "temporary": 0,
    "exportable": ROUNDS,
    "answers": 0,
}
EXPECTED_HISTORY = {"records": ROUNDS, "put_items": ROUNDS, "removed_ids": 0, "answers": 0}


def default_paths(root: Path) -> tuple[Path, Path]:
    return root / "out" / "stress" / "after-20.sgp", root / "out" / "stress" / "force-stop.json"


def _check_strokes(report: Report, log: Log) -> List[Stroke]:
    strokes: List[Stroke] = []
    for frame in log.frames:
        edit = frame.edit
        label = f"frame[{frame.index}]"
        report.check(edit.action == "ink", f"{label}.action", f"{label}: action {edit.action!r} != 'ink'")
        report.check(not edit.remove, f"{label}.remove", f"{label}: unexpected remove {list(edit.remove)}")
        report.check(edit.answer is None, f"{label}.answer", f"{label}: unexpected QA record")
        report.check(len(edit.put) == 1, f"{label}.put_count", f"{label}: expected 1 put item, got {len(edit.put)}")
        if not edit.put:
            continue
        item = edit.put[0]
        if not report.check(isinstance(item, Stroke), f"{label}.stroke", f"{label}: item {item.id} is not a stroke"):
            continue
        report.check(item.author == USER, f"{label}.author", f"{label}: stroke {item.id} is not USER-authored")
        report.check(item.side == FRONT, f"{label}.side", f"{label}: stroke {item.id} is not on the front")
        report.check(item.kept, f"{label}.kept", f"{label}: stroke {item.id} is temporary")
        report.check(item.qa == "", f"{label}.qa", f"{label}: stroke {item.id} carries qa {item.qa!r}")
        report.check(item.tool == PEN, f"{label}.tool", f"{label}: stroke {item.id} tool {item.tool} != PEN")
        report.check(not is_green(item.color), f"{label}.color", f"{label}: USER stroke {item.id} uses the AI green")
        points = item.points
        report.check(len(points) >= 1, f"{label}.points", f"{label}: stroke {item.id} has no points")
        report.soft(points[0].ms == 0, f"{label}.ms_zero", f"{label}: first point ms is {points[0].ms}")
        report.soft(
            all(b.ms > a.ms for a, b in zip(points, points[1:])),
            f"{label}.ms_monotonic",
            f"{label}: point ms is not strictly increasing",
        )
        report.soft(len(points) >= 2, f"{label}.swipe", f"{label}: stroke {item.id} has a single point")
        strokes.append(item)
    return strokes


def _check_uniqueness(report: Report, strokes: List[Stroke]) -> None:
    ids = [s.id for s in strokes]
    starts = [s.started for s in strokes]
    boxes = [s.box() for s in strokes]
    report.check(len(set(ids)) == len(ids), "strokes.ids_unique", f"duplicate stroke ids: {_duplicates(ids)}")
    report.check(
        len(set(starts)) == len(starts),
        "strokes.started_unique",
        f"duplicate stroke start times: {_duplicates(starts)}",
    )
    report.check(len(set(boxes)) == len(boxes), "strokes.boxes_unique", "two strokes share the same bounding box")
    report.facts["stroke_ids"] = ids


def _duplicates(values: List[Any]) -> List[Any]:
    seen = set()
    repeated = []
    for value in values:
        if value in seen and value not in repeated:
            repeated.append(value)
        seen.add(value)
    return repeated


def _load_force_stop(report: Report, path: Path) -> Optional[List[Dict[str, Any]]]:
    if not path.is_file():
        report.fail("force_stop.missing", f"{path.name} is missing; the stress evidence is incomplete")
        return None
    try:
        document = json.loads(path.read_text(encoding="utf-8"))
    except (json.JSONDecodeError, UnicodeDecodeError) as exc:
        report.fail("force_stop.json", f"{path.name} is not valid JSON: {exc}")
        return None
    if not isinstance(document, list):
        report.fail("force_stop.json", f"{path.name} is not a JSON array")
        return None
    return document


def _check_force_stop(report: Report, log: Log, entries: List[Dict[str, Any]], path: Path) -> None:
    report.check(len(entries) == ROUNDS, "force_stop.rounds", f"{len(entries)} round(s) recorded, expected {ROUNDS}")
    ends = log.frame_ends
    recorded: List[int] = []
    for index, entry in enumerate(entries):
        label = f"force_stop[{index}]"
        if not isinstance(entry, dict):
            report.fail(f"{label}.shape", f"{label}: entry is not an object")
            continue
        report.check(entry.get("round") == index + 1, f"{label}.round", f"{label}: round {entry.get('round')!r} != {index + 1}")
        report.check(entry.get("prefix") is True, f"{label}.prefix", f"{label}: prefix is not true")
        report.check(entry.get("reopened") is True, f"{label}.reopened", f"{label}: reopened is not true")
        size = entry.get("bytes")
        if not isinstance(size, int) or isinstance(size, bool):
            report.fail(f"{label}.bytes", f"{label}: bytes {size!r} is not an integer")
            continue
        recorded.append(size)
        if index < len(ends):
            report.check(
                size == ends[index],
                f"{label}.boundary",
                f"{label}: recorded {size} bytes, but frame {index} ends at {ends[index]}",
            )
        else:
            report.fail(f"{label}.boundary", f"{label}: no frame {index} in the page log")
    if len(recorded) == len(entries):
        report.check(
            all(b > a for a, b in zip(recorded, recorded[1:])),
            "force_stop.growth",
            "recorded byte sizes do not strictly increase",
        )
        report.check(
            not recorded or recorded[-1] == log.size,
            "force_stop.final_size",
            f"last recorded size {recorded[-1] if recorded else None} != file size {log.size}",
        )
        report.facts["round_bytes"] = recorded
        report.facts["frame_spans"] = [frame.span for frame in log.frames]
    report.facts["force_stop"] = path.name


def check_stress(
    sgp_path: Path,
    force_stop_path: Path,
    root: Optional[Path] = None,
    do_crosscheck: bool = True,
) -> Report:
    """Assert the 20-round force-stop stress evidence."""
    report = Report(sgp_path.name)
    if not sgp_path.is_file():
        report.status = "missing"
        report.fail("evidence.missing", f"{sgp_path.as_posix()} has not been produced yet")
        return report
    data = sgp_path.read_bytes()
    report.facts["bytes"] = len(data)
    report.facts["sha256"] = hashlib.sha256(data).hexdigest()
    try:
        log = wire.parse(data)
    except wire.FormatError as exc:
        report.status = "format_error"
        report.fail("spec.parse", str(exc))
        return report

    facts = verify_facts(log)
    report.facts.update({k: v for k, v in facts.items() if k not in ("scene", "history")})
    report.facts["scene"] = facts["scene"]
    report.facts["history"] = facts["history"]

    check_spec(report, log, require_no_tail=True, require_unique_frames=True)
    report.check(log.status == "ok", "evidence.no_tail", f"status {log.status!r} is not 'ok'")
    report.check(
        len(log.frames) == ROUNDS,
        "frames.count",
        f"{len(log.frames)} frame(s), expected {ROUNDS} (one per round)",
    )

    strokes = _check_strokes(report, log)
    _check_uniqueness(report, strokes)

    page = replay(log)
    scene = scene_stats(page)
    history = facts["history"]
    for key, expected in EXPECTED_SCENE.items():
        report.check(scene[key] == expected, f"scene.{key}", f"scene.{key} = {scene[key]}, expected {expected}")
    for key, expected in EXPECTED_HISTORY.items():
        report.check(history[key] == expected, f"history.{key}", f"history.{key} = {history[key]}, expected {expected}")
    report.check(
        len(exportable(page)) == ROUNDS,
        "scene.exportable",
        f"exportable set has {len(exportable(page))} items, expected {ROUNDS}",
    )

    entries = _load_force_stop(report, force_stop_path)
    if entries is not None:
        _check_force_stop(report, log, entries, force_stop_path)

    if do_crosscheck and root is not None:
        crosscheck_file(sgp_path, log, root, report)
    return report
