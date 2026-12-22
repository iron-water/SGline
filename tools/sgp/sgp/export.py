"""JSON export and diagnostics for SGP page logs.

Public export follows store/FORMAT.md: only current-scene items with
``side=FRONT`` and ``kept=true`` are exported; back drafts, temporary items,
the edit history and the Q&A log stay in the local original ``.sgp``.
"""

from __future__ import annotations

import hashlib
from typing import Any, Dict, Iterable, Sequence, TYPE_CHECKING

from .scene import (
    PAGE_H,
    PAGE_W,
    Page,
    Stroke,
    Obj,
    edit_to_json,
    f32_json,
    item_to_json,
    qa_to_json,
)

if TYPE_CHECKING:  # pragma: no cover
    from .format import ReadResult

__all__ = [
    "EXPORT_FORMAT",
    "SAMPLE_MANIFEST_FORMAT",
    "VERIFY_FORMAT",
    "page_stats",
    "history_stats",
    "export_public",
    "export_local",
    "verify_report",
]

EXPORT_FORMAT = "sgp-export/1"
VERIFY_FORMAT = "sgp-verify/1"
SAMPLE_MANIFEST_FORMAT = "sgp-samples/1"


def page_stats(page: Page) -> Dict[str, int]:
    items = page.items
    strokes = [i for i in items if isinstance(i, Stroke)]
    objects = [i for i in items if isinstance(i, Obj)]
    return {
        "items": len(items),
        "strokes": len(strokes),
        "objects": len(objects),
        "points": sum(len(s.points) for s in strokes),
        "user": sum(1 for i in items if i.author.name == "USER"),
        "ai": sum(1 for i in items if i.author.name == "AI"),
        "front": sum(1 for i in items if i.side.name == "FRONT"),
        "back": sum(1 for i in items if i.side.name == "BACK"),
        "kept": sum(1 for i in items if i.kept),
        "temporary": sum(1 for i in items if not i.kept),
        "exportable": len(page.exportable()),
        "answers": len(page.answers),
    }


def history_stats(edits: Sequence[Any]) -> Dict[str, int]:
    put_items = [item for edit in edits for item in edit.put]
    return {
        "records": len(edits),
        "put_items": len(put_items),
        "removed_ids": sum(len(edit.remove) for edit in edits),
        "answers": sum(1 for edit in edits if edit.answer is not None),
    }


def export_public(page: Page) -> Dict[str, Any]:
    """External JSON export: current scene, FRONT and kept items only."""
    return {
        "format": EXPORT_FORMAT,
        "scope": "export",
        "width": f32_json(PAGE_W),
        "height": f32_json(PAGE_H),
        "items": [item_to_json(item) for item in page.exportable()],
    }


def export_local(edits: Iterable[Any], page: Page) -> Dict[str, Any]:
    """Local debugging export: full edit history, all items and Q&A log."""
    edits = tuple(edits)
    return {
        "format": EXPORT_FORMAT,
        "scope": "local",
        "width": f32_json(PAGE_W),
        "height": f32_json(PAGE_H),
        "edits": [edit_to_json(edit) for edit in edits],
        "page": {
            "items": [item_to_json(item) for item in page.items],
            "answers": [qa_to_json(answer) for answer in page.answers],
        },
    }


def verify_report(*, file_name: str, data: bytes, result: "ReadResult") -> Dict[str, Any]:
    from .scene import replay

    page = replay(result.edits)
    report: Dict[str, Any] = {
        "format": VERIFY_FORMAT,
        "file": file_name,
        "ok": True,
        "status": result.status,
        "bytes": result.file_bytes,
        "good_bytes": result.good_bytes,
        "tail_bytes": result.tail_bytes,
        "sha256": hashlib.sha256(data).hexdigest(),
        "frames": len(result.edits),
        "history": history_stats(result.edits),
        "scene": page_stats(page),
    }
    if result.status in ("tail", "signature_prefix"):
        report["tail"] = {
            "offset": result.good_bytes,
            "bytes": result.tail_bytes,
            "reason": result.tail_reason,
        }
    return report
