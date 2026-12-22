"""Evidence assertions for the page logs in ``out/paper``.

The evidence is a chain of three byte-prefix snapshots of page 1:

* ``ink.sgp``      2 frames   two USER front strokes (the question)
* ``paper.sgp``    8 frames   + 3 answer applies, keep, fold, formula insert
* ``reopened.sgp`` 9 frames   + one USER back-side stroke after reopening

Every check below is derived from ``store/FORMAT.md`` and the page semantics
the format implies (front/back, kept/temporary, seam placement, QA records
tied to apply effects), not from copying numbers out of ``tools/sgp``.
"""

from __future__ import annotations

import hashlib
import json
from dataclasses import replace
from pathlib import Path
from typing import Any, Dict, List, Optional, Tuple

from . import wire
from .checks import Report, check_spec, verify_facts
from .crosscheck import crosscheck_file
from .replay import exportable, is_green, replay, scene_stats, stroke_timeline
from .wire import BACK, FRONT, PEN, USER, Edit, Item, Log, Obj, Stroke

PAPER_FILES = ("ink.sgp", "paper.sgp", "reopened.sgp")

EXPECTED_FRAMES = {"ink.sgp": 2, "paper.sgp": 8, "reopened.sgp": 9}
EXPECTED_ACTIONS = {
    "ink.sgp": ("ink", "ink"),
    "paper.sgp": ("ink", "ink", "answer", "answer", "answer", "keep", "fold", "insert"),
    "reopened.sgp": ("ink", "ink", "answer", "answer", "answer", "keep", "fold", "insert", "ink"),
}
# Scene counts that follow from the format and the recorded flow (not from input sampling noise).
EXPECTED_SCENE = {
    "ink.sgp": {"items": 2, "strokes": 2, "objects": 0, "user": 2, "ai": 0, "front": 2, "back": 0,
                "kept": 2, "temporary": 0, "exportable": 2, "answers": 0},
    "paper.sgp": {"items": 6, "strokes": 3, "objects": 3, "user": 3, "ai": 3, "front": 6, "back": 0,
                  "kept": 6, "temporary": 0, "exportable": 6, "answers": 3},
    "reopened.sgp": {"items": 7, "strokes": 4, "objects": 3, "user": 4, "ai": 3, "front": 6, "back": 1,
                     "kept": 7, "temporary": 0, "exportable": 6, "answers": 3},
}
EXPECTED_HISTORY = {
    "ink.sgp": {"records": 2, "put_items": 2, "removed_ids": 0, "answers": 0},
    "paper.sgp": {"records": 8, "put_items": 10, "removed_ids": 0, "answers": 3},
    "reopened.sgp": {"records": 9, "put_items": 11, "removed_ids": 0, "answers": 3},
}
EXPECTED_ANSWER_IDS = ("Q1:c0", "Q1:c1", "Q1:c2")
LONG_ANSWER_CHARS = 48  # answers longer than 48 characters go to the seam


# --------------------------------------------------------------------------- #
# Small helpers
# --------------------------------------------------------------------------- #


def _edit(report: Report, log: Log, index: int) -> Optional[Edit]:
    if index < len(log.frames):
        return log.frames[index].edit
    report.fail("evidence.frame_missing", f"frame {index} is absent (only {len(log.frames)} frame(s))")
    return None


def single_stroke_frame(report: Report, edit: Edit, label: str, *, author: int, side: int) -> Optional[Stroke]:
    """One frame that puts exactly one stroke and nothing else."""
    ok = True
    ok &= report.check(len(edit.put) == 1, f"{label}.put_count", f"{label}: expected 1 put item, got {len(edit.put)}")
    ok &= report.check(not edit.remove, f"{label}.remove", f"{label}: unexpected remove {list(edit.remove)}")
    ok &= report.check(edit.answer is None, f"{label}.answer", f"{label}: unexpected QA record")
    ok &= report.check(edit.action == "ink", f"{label}.action", f"{label}: action {edit.action!r} != 'ink'")
    if not edit.put:
        return None
    item = edit.put[0]
    if not report.check(isinstance(item, Stroke), f"{label}.stroke", f"{label}: put item {item.id} is not a stroke"):
        return None
    report.check(item.author == author, f"{label}.author", f"{label}: author {item.author} != {author}")
    report.check(item.side == side, f"{label}.side", f"{label}: side {item.side} != {side}")
    report.check(item.kept, f"{label}.kept", f"{label}: stroke is temporary")
    report.check(item.qa == "", f"{label}.qa", f"{label}: unexpected qa {item.qa!r}")
    report.check(item.tool == PEN, f"{label}.tool", f"{label}: tool {item.tool} != PEN")
    report.check(not is_green(item.color), f"{label}.color", f"{label}: USER stroke uses the AI green")
    timeline = stroke_timeline(item)
    report.check(timeline["points"] >= 1, f"{label}.points", f"{label}: stroke has no points")
    report.soft(timeline["starts_at_zero"], f"{label}.ms_zero", f"{label}: first point ms is {timeline['first_ms']}")
    report.soft(timeline["monotonic_ms"], f"{label}.ms_monotonic", f"{label}: point ms is not strictly increasing")
    return item


def _check_green_only_ai(report: Report, page_items: Tuple[Item, ...]) -> None:
    for item in page_items:
        if isinstance(item, Stroke):
            report.check(
                is_green(item.color) == (item.author == wire.AI),
                "evidence.green_only_ai",
                f"stroke {item.id} author {item.author} colour #{item.color & 0xFFFFFFFF:08x} breaks 'green belongs to AI'",
            )


def _calls(report: Report, label: str, text: str) -> Optional[List[Dict[str, Any]]]:
    try:
        parsed = json.loads(text)
    except (json.JSONDecodeError, TypeError) as exc:
        report.fail(f"{label}.calls", f"{label}: calls is not JSON: {exc}")
        return None
    if not isinstance(parsed, list) or not parsed:
        report.fail(f"{label}.calls", f"{label}: calls is not a non-empty JSON array")
        return None
    return parsed


# --------------------------------------------------------------------------- #
# Per-file semantic checks
# --------------------------------------------------------------------------- #


def _check_ink(report: Report, log: Log) -> Tuple[Optional[Stroke], Optional[Stroke]]:
    first = second = None
    for index in (0, 1):
        edit = _edit(report, log, index)
        if edit is None:
            continue
        stroke = single_stroke_frame(report, edit, f"ink[{index}]", author=USER, side=FRONT)
        if index == 0:
            first = stroke
        else:
            second = stroke
    if first and second:
        report.check(first.id != second.id, "ink.ids_unique", "the two ink strokes share an id")
        report.check(
            first.line != "" and second.line != "",
            "ink.line_id",
            f"ink strokes lack a stable line id (lines {first.line!r}, {second.line!r})",
        )
        report.check(
            first.line == second.line,
            "ink.same_line",
            f"the two ink strokes resolved to different lines ({first.line!r} vs {second.line!r})",
        )
    return first, second


def _check_paper(report: Report, log: Log) -> None:
    target_line: Optional[str] = None
    ink_edits: List[Optional[Edit]] = []
    for index in (0, 1):
        edit = _edit(report, log, index)
        ink_edits.append(edit)
        if edit is not None:
            single_stroke_frame(report, edit, f"ink[{index}]", author=USER, side=FRONT)
    first = ink_edits[0]
    if first is not None and first.put and isinstance(first.put[0], Stroke):
        target_line = first.put[0].line or None

    temporary: List[Item] = []
    for index in (2, 3, 4):
        edit = _edit(report, log, index)
        if edit is None:
            continue
        label = f"answer[{index}]"
        report.check(edit.action == "answer", f"{label}.action", f"{label}: action {edit.action!r} != 'answer'")
        report.check(not edit.remove, f"{label}.remove", f"{label}: unexpected remove {list(edit.remove)}")
        answer = edit.answer
        if not report.check(answer is not None, f"{label}.qa", f"{label}: no QA record"):
            continue
        expected_id = EXPECTED_ANSWER_IDS[index - 2]
        report.check(answer.id == expected_id, f"{label}.id", f"{label}: QA id {answer.id!r} != {expected_id!r}")
        report.check(
            target_line is not None and answer.target == target_line,
            f"{label}.target",
            f"{label}: QA target {answer.target!r} != question line {target_line!r}",
        )
        report.check(len(edit.put) == 1, f"{label}.put_count", f"{label}: expected 1 put item, got {len(edit.put)}")
        if not edit.put:
            continue
        item = edit.put[0]
        temporary.append(item)
        req = answer.id.split(":", 1)[0]
        report.check(item.author == wire.AI, f"{label}.author", f"{label}: item {item.id} is not AI-authored")
        report.check(item.side == FRONT, f"{label}.side", f"{label}: item {item.id} is not on the front")
        report.check(not item.kept, f"{label}.kept", f"{label}: item {item.id} is not temporary before keep")
        report.check(item.qa == req, f"{label}.qa_tag", f"{label}: item {item.id} qa {item.qa!r} != {req!r}")

        effects = _calls(report, label, answer.calls)
        if effects is None:
            continue
        report.check(len(effects) == 1, f"{label}.calls_len", f"{label}: expected one apply effect, got {len(effects)}")
        effect = effects[0]
        report.check(effect.get("type") == "apply", f"{label}.calls_type", f"{label}: effect is not an apply")
        report.check(
            answer.id == f"{req}:{effect.get('id')}",
            f"{label}.calls_id",
            f"{label}: QA id {answer.id!r} does not match effect id {effect.get('id')!r}",
        )
        arguments = effect.get("arguments") or {}
        if index == 2:
            if not report.check(isinstance(item, Stroke), f"{label}.mark_stroke", f"{label}: mark did not land as a stroke"):
                continue
            report.check(effect.get("name") == "mark", f"{label}.name", f"{label}: expected mark, got {effect.get('name')!r}")
            report.check(
                is_green(item.color),
                f"{label}.green",
                f"{label}: AI mark stroke colour {hex(item.color & 0xFFFFFFFF)} is not green",
            )
            report.check(
                arguments.get("target") == answer.target,
                f"{label}.mark_target",
                f"{label}: mark target {arguments.get('target')!r} != QA target {answer.target!r}",
            )
        else:
            if not report.check(isinstance(item, Obj), f"{label}.write_obj", f"{label}: write did not land as an object"):
                continue
            report.check(effect.get("name") == "write", f"{label}.name", f"{label}: expected write, got {effect.get('name')!r}")
            report.check(item.kind == "text", f"{label}.kind", f"{label}: write landed as kind {item.kind!r}")
            report.check(
                arguments.get("near") == answer.target,
                f"{label}.near",
                f"{label}: write near {arguments.get('near')!r} != QA target {answer.target!r}",
            )
            report.check(
                arguments.get("text") == item.body,
                f"{label}.text",
                f"{label}: write text does not match the stored body of {item.id}",
            )
            if index == 3:
                report.check(item.seam is None, f"{label}.seam", f"{label}: short answer should stay beside the target")
                report.check(
                    len(item.body) <= LONG_ANSWER_CHARS,
                    f"{label}.short",
                    f"{label}: short answer is {len(item.body)} chars (> {LONG_ANSWER_CHARS})",
                )
            else:
                if report.check(item.seam is not None, f"{label}.seam", f"{label}: long answer is not in the seam"):
                    report.check(
                        0 <= item.seam <= 842,
                        f"{label}.seam_range",
                        f"{label}: seam {item.seam} is outside the page",
                    )
                report.check(
                    len(item.body) > LONG_ANSWER_CHARS,
                    f"{label}.long",
                    f"{label}: long answer is only {len(item.body)} chars (<= {LONG_ANSWER_CHARS})",
                )

    if len(temporary) == 3:
        keep = _edit(report, log, 5)
        if keep is not None:
            label = "keep"
            report.check(keep.action == "keep", f"{label}.action", f"{label}: action {keep.action!r} != 'keep'")
            report.check(not keep.remove, f"{label}.remove", f"{label}: unexpected remove {list(keep.remove)}")
            report.check(keep.answer is None, f"{label}.answer", f"{label}: keep must not add a QA record")
            report.check(
                [i.id for i in keep.put] == [i.id for i in temporary],
                f"{label}.ids",
                f"{label}: re-put ids {[i.id for i in keep.put]} != answered ids {[i.id for i in temporary]}",
            )
            for original, updated in zip(temporary, keep.put):
                report.check(
                    updated == replace(original, kept=True),
                    f"{label}.promote",
                    f"{label}: {updated.id} changed beyond kept=True",
                )

        fold = _edit(report, log, 6)
        if fold is not None:
            label = "fold"
            seam_item = temporary[2]
            report.check(fold.action == "fold", f"{label}.action", f"{label}: action {fold.action!r} != 'fold'")
            report.check(not fold.remove, f"{label}.remove", f"{label}: unexpected remove {list(fold.remove)}")
            report.check(len(fold.put) == 1, f"{label}.put_count", f"{label}: expected 1 put item, got {len(fold.put)}")
            if fold.put:
                folded = fold.put[0]
                report.check(
                    folded.id == seam_item.id,
                    f"{label}.id",
                    f"{label}: folded item {folded.id} is not the seam answer {seam_item.id}",
                )
                report.check(
                    folded == replace(replace(seam_item, kept=True), folded=True),
                    f"{label}.folded",
                    f"{label}: {folded.id} changed beyond folded=True",
                )

    insert = _edit(report, log, 7)
    if insert is not None:
        label = "insert"
        report.check(insert.action == "insert", f"{label}.action", f"{label}: action {insert.action!r} != 'insert'")
        report.check(not insert.remove, f"{label}.remove", f"{label}: unexpected remove {list(insert.remove)}")
        report.check(insert.answer is None, f"{label}.answer", f"{label}: insert must not add a QA record")
        report.check(len(insert.put) == 1, f"{label}.put_count", f"{label}: expected 1 put item, got {len(insert.put)}")
        if insert.put and report.check(
            isinstance(insert.put[0], Obj), f"{label}.obj", f"{label}: inserted item is not an object"
        ):
            formula: Obj = insert.put[0]  # type: ignore[assignment]
            report.check(formula.kind == "formula", f"{label}.kind", f"{label}: kind {formula.kind!r} != 'formula'")
            report.check(formula.author == USER, f"{label}.author", f"{label}: formula author {formula.author} != USER")
            report.check(formula.kept, f"{label}.kept", f"{label}: inserted formula is temporary")
            report.check(formula.qa == "", f"{label}.qa", f"{label}: inserted formula carries qa {formula.qa!r}")
            report.check(formula.body.strip() != "", f"{label}.body", f"{label}: formula body is empty")
            report.check(formula.seam is None, f"{label}.seam", f"{label}: inline formula must not sit in the seam")


def _check_reopened(report: Report, log: Log, paper: Optional[Log]) -> None:
    if paper is not None:
        shared = min(len(log.frames), len(paper.frames))
        report.check(
            shared == len(paper.frames)
            and all(a.payload == b.payload for a, b in zip(paper.frames, log.frames)),
            "reopened.extends_paper",
            "reopened.sgp does not replay paper.sgp frame for frame",
        )
    edit = _edit(report, log, 8)
    if edit is None:
        return
    stroke = single_stroke_frame(report, edit, "back[8]", author=USER, side=BACK)
    page = replay(log)
    exportable_ids = {i.id for i in exportable(page)}
    report.check(
        all(i.side == FRONT for i in page.items if i.id in exportable_ids),
        "reopened.export_front_only",
        "exportable items include a back-side item",
    )
    if stroke is not None:
        report.check(
            stroke.id not in exportable_ids,
            "reopened.back_excluded",
            f"back stroke {stroke.id} leaked into the exportable set",
        )
        back_points = len(stroke.points)
        if paper is not None:
            front_points = scene_stats(replay(paper))["points"]
            report.check(
                scene_stats(page)["points"] == front_points + back_points,
                "reopened.points",
                "reopened point total is not paper points + back stroke points",
            )


# --------------------------------------------------------------------------- #
# Entry point
# --------------------------------------------------------------------------- #


def _compare_counts(report: Report, log: Log, name: str) -> None:
    facts = verify_facts(log)
    scene = facts["scene"]
    history = facts["history"]
    for key, expected in EXPECTED_SCENE[name].items():
        report.check(scene[key] == expected, f"scene.{key}", f"scene.{key} = {scene[key]}, expected {expected}")
    for key, expected in EXPECTED_HISTORY[name].items():
        report.check(history[key] == expected, f"history.{key}", f"history.{key} = {history[key]}, expected {expected}")
    report.facts["scene"] = scene
    report.facts["history"] = history
    report.facts["points"] = scene["points"]


def check_paper(
    directory: Path,
    root: Optional[Path] = None,
    do_crosscheck: bool = True,
) -> List[Report]:
    """Assert the frozen D evidence in ``directory``; one report per file."""
    reports: List[Report] = []
    logs: Dict[str, Log] = {}
    raw: Dict[str, bytes] = {}

    for name in PAPER_FILES:
        path = directory / name
        report = Report(name)
        reports.append(report)
        if not path.is_file():
            report.status = "missing"
            report.fail("evidence.missing", f"{name} is missing from {directory.as_posix()}")
            continue
        data = path.read_bytes()
        raw[name] = data
        report.facts["bytes"] = len(data)
        report.facts["sha256"] = hashlib.sha256(data).hexdigest()
        try:
            log = wire.parse(data)
        except wire.FormatError as exc:
            report.status = "format_error"
            report.fail("spec.parse", str(exc))
            continue
        logs[name] = log
        report.facts.update({k: v for k, v in verify_facts(log).items() if k not in ("scene", "history")})

        check_spec(report, log, require_no_tail=True, require_unique_frames=True)

        report.check(log.status == "ok", "evidence.no_tail", f"status {log.status!r} is not 'ok'")
        report.check(
            len(log.frames) == EXPECTED_FRAMES[name],
            "frames.count",
            f"{len(log.frames)} frame(s), expected {EXPECTED_FRAMES[name]}",
        )
        actions = tuple(f.edit.action for f in log.frames)
        report.check(
            actions == EXPECTED_ACTIONS[name],
            "frames.actions",
            f"frame actions {actions} != {EXPECTED_ACTIONS[name]}",
        )
        _compare_counts(report, log, name)
        page = replay(log)
        _check_green_only_ai(report, page.items)
        report.check(
            all(i.side == FRONT for i in exportable(page)),
            "evidence.export_front_only",
            "exportable set includes back-side items",
        )

        if name == "ink.sgp":
            _check_ink(report, log)
        elif name == "paper.sgp":
            _check_paper(report, log)
        elif name == "reopened.sgp":
            _check_reopened(report, log, logs.get("paper.sgp"))

        if do_crosscheck and root is not None:
            crosscheck_file(path, log, root, report)

    # Append-only chain across the three saved snapshots.
    chain = [n for n in PAPER_FILES if n in raw]
    for earlier, later in zip(chain, chain[1:]):
        target_report = next(r for r in reports if r.name == later)
        target_report.check(
            raw[later].startswith(raw[earlier]) and len(raw[later]) > len(raw[earlier]),
            "evidence.append_only",
            f"{later} does not extend {earlier} byte for byte",
        )

    directory_report = Report(f"{directory.as_posix()}/")
    directory_report.facts["files"] = sorted(p.name for p in directory.glob("*.sgp"))
    unexpected = sorted(set(p.name for p in directory.glob("*.sgp")) - set(PAPER_FILES))
    if unexpected:
        directory_report.warn("evidence.unclassified", f"unclassified .sgp files: {', '.join(unexpected)}")
    if any(r.status == "missing" for r in reports):
        directory_report.status = "missing"
    reports.append(directory_report)
    return reports
