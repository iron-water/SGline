"""Black-box cross-check against ``tools/sgp`` (the other implementation).

This verifier never imports ``tools/sgp``: it runs its CLI in a subprocess and
compares the ``sgp-verify/1`` report and the ``export --local`` JSON with its
own decode.  Any disagreement is a hard failure: two independent
readers of ``store/FORMAT.md`` must agree on every number and every item.
"""

from __future__ import annotations

import json
import struct
import subprocess
import sys
import tempfile
from pathlib import Path
from typing import Any, Dict, Optional

from .checks import Report, verify_facts
from .replay import argb_hex, replay
from .wire import AUTHOR_NAMES, SIDE_NAMES, TOOL_NAMES, Log, Obj, Stroke

VERIFY_KEYS = ("status", "bytes", "good_bytes", "tail_bytes", "frames", "sha256")


def entry_point(root: Path) -> Path:
    return root / "tools" / "sgp" / "run.py"


def available(root: Path) -> bool:
    return entry_point(root).is_file()


def _run(entry: Path, *args: str) -> subprocess.CompletedProcess:
    return subprocess.run(
        [sys.executable, str(entry), *args],
        capture_output=True,
        text=True,
        encoding="utf-8",
        errors="replace",
        timeout=120,
    )


def _f32(value: float) -> float:
    """Widen a binary32 value the same way on both sides of the comparison.

    ``tools/sgp`` prints the shortest decimal that round-trips to the stored
    binary32 (``1.6``), while this verifier keeps the exact widened double
    (``1.600000023841858``); both denote the same four bytes.
    """
    return struct.unpack("<f", struct.pack("<f", float(value)))[0]


def _item_projection(item: Any) -> Dict[str, Any]:
    common = {
        "author": AUTHOR_NAMES[item.author],
        "side": SIDE_NAMES[item.side],
        "qa": item.qa,
        "kept": item.kept,
        "id": item.id,
    }
    if isinstance(item, Stroke):
        return {
            "type": "stroke",
            **common,
            "points": [[_f32(p.x), _f32(p.y), _f32(p.pressure), _f32(p.tilt), p.ms] for p in item.points],
            "brush": {"tool": TOOL_NAMES[item.tool], "color": argb_hex(item.color), "width": _f32(item.width)},
            "started": item.started,
            "line": item.line,
            "seam": None if item.seam is None else _f32(item.seam),
            "folded": item.folded,
        }
    obj: Obj = item
    return {
        "type": "obj",
        **common,
        "kind": obj.kind,
        "box": {
            "left": _f32(obj.left),
            "top": _f32(obj.top),
            "right": _f32(obj.right),
            "bottom": _f32(obj.bottom),
        },
        "body": obj.body,
        "seam": None if obj.seam is None else _f32(obj.seam),
        "folded": obj.folded,
        "source": obj.source,
    }


def _json_item_projection(doc: Dict[str, Any]) -> Dict[str, Any]:
    common = {
        "author": doc["author"],
        "side": doc["side"],
        "qa": doc["qa"],
        "kept": doc["kept"],
        "id": doc["id"],
    }
    if doc["type"] == "stroke":
        return {
            "type": "stroke",
            **common,
            "points": [[_f32(p["x"]), _f32(p["y"]), _f32(p["pressure"]), _f32(p["tilt"]), p["ms"]] for p in doc["points"]],
            "brush": {
                "tool": doc["brush"]["tool"],
                "color": doc["brush"]["color"],
                "width": _f32(doc["brush"]["width"]),
            },
            "started": doc["started"],
            "line": doc["line"],
            "seam": None if doc.get("seam") is None else _f32(doc["seam"]),
            "folded": doc.get("folded", False),
        }
    return {
        "type": "obj",
        **common,
        "kind": doc["kind"],
        "box": {key: _f32(value) for key, value in doc["box"].items()},
        "body": doc["body"],
        "seam": None if doc["seam"] is None else _f32(doc["seam"]),
        "folded": doc["folded"],
        "source": doc["source"],
    }


def _first_difference(left: Any, right: Any, path: str = "") -> Optional[str]:
    if type(left) is not type(right):
        return f"{path or '<root>'}: type {type(left).__name__} vs {type(right).__name__}"
    if isinstance(left, dict):
        if set(left) != set(right):
            return f"{path or '<root>'}: keys {sorted(left)} vs {sorted(right)}"
        for key in sorted(left):
            found = _first_difference(left[key], right[key], f"{path}.{key}" if path else key)
            if found:
                return found
        return None
    if isinstance(left, list):
        if len(left) != len(right):
            return f"{path or '<root>'}: length {len(left)} vs {len(right)}"
        for index, (a, b) in enumerate(zip(left, right)):
            found = _first_difference(a, b, f"{path}[{index}]")
            if found:
                return found
        return None
    if left != right:
        return f"{path or '<root>'}: {left!r} vs {right!r}"
    return None


def crosscheck_file(path: Path, log: Log, root: Path, report: Report) -> bool:
    """Compare one parsed file against ``tools/sgp verify`` and ``export --local``."""
    entry = entry_point(root)
    if not entry.is_file():
        report.warn("crosscheck.skipped", "tools/sgp/run.py is absent; cross-check skipped")
        return False

    completed = _run(entry, "verify", str(path))
    if completed.returncode != 0:
        detail = (completed.stdout or completed.stderr).strip().splitlines()
        report.fail(
            "crosscheck.verify",
            f"tools/sgp verify exited {completed.returncode} on a file tools/checks decoded: "
            f"{detail[-1] if detail else 'no output'}",
        )
    else:
        try:
            theirs = json.loads(completed.stdout)
        except json.JSONDecodeError as exc:
            report.fail("crosscheck.verify", f"tools/sgp verify output is not JSON: {exc}")
        else:
            page = replay(log)
            mine = verify_facts(log)
            for key in VERIFY_KEYS:
                if mine[key] != theirs.get(key):
                    report.fail("crosscheck.verify", f"verify.{key}: tools/checks {mine[key]!r} vs tools/sgp {theirs.get(key)!r}")
            for key in ("history", "scene"):
                difference = _first_difference(mine[key], theirs.get(key), key)
                if difference:
                    report.fail("crosscheck.verify", f"verify.{key} differs: {difference}")
            if mine.get("tail") != theirs.get("tail"):
                report.fail("crosscheck.verify", f"verify.tail: tools/checks {mine.get('tail')!r} vs tools/sgp {theirs.get('tail')!r}")

    with tempfile.TemporaryDirectory(prefix="sgpcheck-") as scratch:
        out = Path(scratch) / "local.json"
        completed = _run(entry, "export", str(path), "--local", "--out", str(out))
        if completed.returncode != 0 or not out.is_file():
            detail = (completed.stderr or completed.stdout).strip().splitlines()
            report.fail(
                "crosscheck.export",
                f"tools/sgp export --local failed ({completed.returncode}): {detail[-1] if detail else 'no output'}",
            )
        else:
            document = json.loads(out.read_text(encoding="utf-8"))
            edits = document.get("edits", [])
            if len(edits) != len(log.frames):
                report.fail("crosscheck.export", f"edit count: tools/checks {len(log.frames)} vs tools/sgp {len(edits)}")
            else:
                for frame, theirs in zip(log.frames, edits):
                    edit = frame.edit
                    if theirs.get("action") != edit.action or theirs.get("time") != edit.time:
                        report.fail(
                            "crosscheck.export",
                            f"frame {frame.index} action/time: tools/checks {edit.action}/{edit.time} "
                            f"vs tools/sgp {theirs.get('action')}/{theirs.get('time')}",
                        )
                    mine_put = [_item_projection(i) for i in edit.put]
                    theirs_put = [_json_item_projection(i) for i in theirs.get("put", [])]
                    difference = _first_difference(mine_put, theirs_put, f"frame[{frame.index}].put")
                    if difference:
                        report.fail("crosscheck.export", difference)
                    if list(edit.remove) != list(theirs.get("remove", [])):
                        report.fail(
                            "crosscheck.export",
                            f"frame {frame.index} remove: tools/checks {list(edit.remove)} vs tools/sgp {theirs.get('remove')}",
                        )
                    mine_answer = None if edit.answer is None else [edit.answer.id, edit.answer.target, edit.answer.calls]
                    their_answer = theirs.get("answer")
                    their_answer = (
                        None
                        if their_answer is None
                        else [their_answer.get("id"), their_answer.get("target"), their_answer.get("calls")]
                    )
                    if mine_answer != their_answer:
                        report.fail(
                            "crosscheck.export",
                            f"frame {frame.index} answer: tools/checks {mine_answer!r} vs tools/sgp {their_answer!r}",
                        )
            page = replay(log)
            theirs_items = [i.get("id") for i in document.get("page", {}).get("items", [])]
            mine_items = [i.id for i in page.items]
            if mine_items != theirs_items:
                report.fail("crosscheck.export", f"page item order: tools/checks {mine_items} vs tools/sgp {theirs_items}")
            theirs_answers = [
                [a.get("id"), a.get("target"), a.get("calls")] for a in document.get("page", {}).get("answers", [])
            ]
            mine_answers = [[a.id, a.target, a.calls] for a in page.answers]
            if mine_answers != theirs_answers:
                report.fail("crosscheck.export", "page answers differ from tools/sgp")
    return True


__all__ = ["available", "crosscheck_file", "entry_point", "VERIFY_KEYS"]
