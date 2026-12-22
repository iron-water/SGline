"""Scene replay and counting for the verifier (from store/FORMAT.md)."""

from __future__ import annotations

from dataclasses import dataclass
from typing import Dict, List, Optional, Tuple

from .wire import AI, BACK, FRONT, USER, Edit, Item, Log, Obj, QA, Stroke


@dataclass(frozen=True)
class Page:
    items: Tuple[Item, ...]
    answers: Tuple[QA, ...]


def apply_edit(page: Page, edit: Edit) -> Page:
    """Remove ids named in ``remove`` and re-put ids, then append ``put`` in order."""
    dropped = set(edit.remove) | {item.id for item in edit.put}
    items = tuple(i for i in page.items if i.id not in dropped) + tuple(edit.put)
    answers = page.answers + ((edit.answer,) if edit.answer is not None else ())
    return Page(items, answers)


def replay(log: Log) -> Page:
    page = Page((), ())
    for frame in log.frames:
        page = apply_edit(page, frame.edit)
    return page


def exportable(page: Page) -> Tuple[Item, ...]:
    """Items the public JSON export may carry: current scene, FRONT and kept only."""
    return tuple(i for i in page.items if i.side == FRONT and i.kept)


def scene_stats(page: Page) -> Dict[str, int]:
    items = page.items
    strokes = [i for i in items if isinstance(i, Stroke)]
    objects = [i for i in items if isinstance(i, Obj)]
    return {
        "items": len(items),
        "strokes": len(strokes),
        "objects": len(objects),
        "points": sum(len(s.points) for s in strokes),
        "user": sum(1 for i in items if i.author == USER),
        "ai": sum(1 for i in items if i.author == AI),
        "front": sum(1 for i in items if i.side == FRONT),
        "back": sum(1 for i in items if i.side == BACK),
        "kept": sum(1 for i in items if i.kept),
        "temporary": sum(1 for i in items if not i.kept),
        "exportable": len(exportable(page)),
        "answers": len(page.answers),
    }


def history_stats(log: Log) -> Dict[str, int]:
    return {
        "records": len(log.frames),
        "put_items": sum(len(f.edit.put) for f in log.frames),
        "removed_ids": sum(len(f.edit.remove) for f in log.frames),
        "answers": sum(1 for f in log.frames if f.edit.answer is not None),
    }


def is_green(color: int) -> bool:
    """True when the ARGB colour is green-dominant (the ink colour reserved for AI)."""
    unsigned = color & 0xFFFFFFFF
    red = (unsigned >> 16) & 0xFF
    green = (unsigned >> 8) & 0xFF
    blue = unsigned & 0xFF
    return green > red and green > blue


def argb_hex(color: int) -> str:
    return f"#{color & 0xFFFFFFFF:08x}"


def item_ids(page: Page) -> Tuple[str, ...]:
    return tuple(i.id for i in page.items)


def find(page: Page, item_id: str) -> Optional[Item]:
    for item in page.items:
        if item.id == item_id:
            return item
    return None


def stroke_timeline(stroke: Stroke) -> Dict[str, object]:
    """Advisory facts about one stroke's point timeline."""
    points = stroke.points
    ms = [p.ms for p in points]
    return {
        "points": len(points),
        "first_ms": ms[0] if ms else None,
        "last_ms": ms[-1] if ms else None,
        "monotonic_ms": all(b > a for a, b in zip(ms, ms[1:])),
        "starts_at_zero": bool(ms) and ms[0] == 0,
    }


def frames_by_index(log: Log) -> List[Edit]:
    return [frame.edit for frame in log.frames]
