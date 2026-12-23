"""Python mirror of ``sgline.scene.Scene.kt`` plus JSON export/import shapes.

Scene.kt is the single public data definition of SGline.  This module mirrors
its data classes (all Float fields are rounded to IEEE binary32 just like
Kotlin ``Float``) and provides the JSON representation used by the ``sgp``
export tool.  The binary page-log format lives in ``sgp.format`` (see
``store/FORMAT.md``).
"""

from __future__ import annotations

import math
import struct
from dataclasses import dataclass
from enum import Enum, IntEnum
from typing import Any, Dict, Iterable, List, Mapping, Optional, Sequence, Tuple, Union

__all__ = [
    "PAGE_W",
    "PAGE_H",
    "f32",
    "f32_json",
    "argb",
    "color_hex",
    "color_from_json",
    "Pt",
    "Box",
    "Tool",
    "Author",
    "Side",
    "Paper",
    "Brush",
    "Stroke",
    "Obj",
    "Item",
    "QA",
    "Edit",
    "Page",
    "replay",
    "pt_to_json",
    "pt_from_json",
    "box_to_json",
    "box_from_json",
    "brush_to_json",
    "brush_from_json",
    "stroke_to_json",
    "obj_to_json",
    "item_to_json",
    "item_from_json",
    "qa_to_json",
    "qa_from_json",
    "edit_to_json",
    "edit_from_json",
    "page_to_json",
    "page_from_json",
]


def f32(value: float) -> float:
    """Round a number to IEEE 754 binary32 (Kotlin ``Float``)."""
    return struct.unpack("<f", struct.pack("<f", float(value)))[0]


PAGE_W = f32(595.0)
PAGE_H = f32(842.0)

# Scene.kt: Brush(tool = Tool.PEN, color = 0xff232323.toInt(), width = 1.6f)
DEFAULT_COLOR = -0x00DCDCDD  # 0xff232323 as signed 32-bit ARGB


def argb(value: int) -> int:
    """Normalize 32-bit ARGB bits to a signed Kotlin ``Int``."""
    if isinstance(value, bool) or not isinstance(value, int):
        raise TypeError("color must be an int")
    if 0x80000000 <= value <= 0xFFFFFFFF:
        return value - 0x100000000
    if -0x80000000 <= value <= 0x7FFFFFFF:
        return value
    raise ValueError(f"color out of 32-bit range: {value!r}")


def color_hex(color: int) -> str:
    """Export an ARGB color as lowercase ``#aarrggbb``."""
    return "#%08x" % (argb(color) & 0xFFFFFFFF)


def color_from_json(value: Any) -> int:
    """Accept ``#aarrggbb`` / ``#rrggbb`` / ``0x...`` / signed or unsigned int."""
    if isinstance(value, bool):
        raise ValueError("invalid color value")
    if isinstance(value, int):
        return argb(value)
    if isinstance(value, str):
        text = value.strip().lower()
        if text.startswith("#"):
            text = text[1:]
        elif text.startswith("0x"):
            text = text[2:]
        if len(text) == 6:
            text = "ff" + text
        if len(text) != 8 or any(c not in "0123456789abcdef" for c in text):
            raise ValueError(f"invalid color string: {value!r}")
        return argb(int(text, 16))
    raise ValueError(f"invalid color value: {value!r}")


def f32_json(value: float):
    """Shortest decimal that round-trips to the same binary32 value.

    Kotlin prints ``Float`` as its shortest decimal form; Python's ``json``
    would otherwise print the double expansion of the binary32 value
    (``1.600000023841858``).  Returns a Python number (int-free, finite).
    """
    v = f32(value)
    if math.isnan(v) or math.isinf(v):
        raise ValueError("non-finite float is not representable in JSON")
    if v == 0.0:
        return 0.0
    packed = struct.pack("<f", v)
    for precision in range(1, 10):
        text = format(v, f".{precision}g")
        if struct.pack("<f", float(text)) == packed:
            return float(text)
    return float(format(v, ".9g"))


def _int_in_range(value: Any, bits: int, name: str) -> int:
    if isinstance(value, bool) or not isinstance(value, int):
        raise TypeError(f"{name} must be an int")
    lo = -(1 << (bits - 1))
    hi = (1 << (bits - 1)) - 1
    if not lo <= value <= hi:
        raise ValueError(f"{name} out of {bits}-bit range: {value!r}")
    return value


class Tool(IntEnum):
    PEN = 0
    HIGHLIGHTER = 1
    ERASER = 2
    LASSO = 3
    PAN = 4
    PARTIAL = 5


class Author(IntEnum):
    USER = 0
    AI = 1


class Side(IntEnum):
    FRONT = 0
    BACK = 1


class Paper(Enum):
    DOTS = "DOTS"
    LINES = "LINES"
    GRID = "GRID"
    PLAIN = "PLAIN"


@dataclass(frozen=True)
class Pt:
    x: float
    y: float
    pressure: float = 0.5
    tilt: float = 0.0
    ms: int = 0

    def __post_init__(self) -> None:
        object.__setattr__(self, "x", f32(self.x))
        object.__setattr__(self, "y", f32(self.y))
        object.__setattr__(self, "pressure", f32(self.pressure))
        object.__setattr__(self, "tilt", f32(self.tilt))
        object.__setattr__(self, "ms", _int_in_range(self.ms, 32, "Pt.ms"))


@dataclass(frozen=True)
class Box:
    left: float
    top: float
    right: float
    bottom: float

    def __post_init__(self) -> None:
        for name in ("left", "top", "right", "bottom"):
            object.__setattr__(self, name, f32(getattr(self, name)))

    @property
    def width(self) -> float:
        return f32(self.right - self.left)

    @property
    def height(self) -> float:
        return f32(self.bottom - self.top)

    @property
    def cx(self) -> float:
        return f32((self.left + self.right) / 2.0)

    @property
    def cy(self) -> float:
        return f32((self.top + self.bottom) / 2.0)

    def contains(self, x: float, y: float) -> bool:
        return self.left <= x <= self.right and self.top <= y <= self.bottom

    def intersects(self, b: "Box") -> bool:
        return (
            self.left <= b.right
            and self.right >= b.left
            and self.top <= b.bottom
            and self.bottom >= b.top
        )

    def translate(self, dx: float, dy: float) -> "Box":
        return Box(self.left + dx, self.top + dy, self.right + dx, self.bottom + dy)

    def pad(self, n: float) -> "Box":
        return Box(self.left - n, self.top - n, self.right + n, self.bottom + n)

    def union(self, b: "Box") -> "Box":
        return Box(
            min(self.left, b.left),
            min(self.top, b.top),
            max(self.right, b.right),
            max(self.bottom, b.bottom),
        )


@dataclass(frozen=True)
class Brush:
    tool: Tool = Tool.PEN
    color: int = DEFAULT_COLOR
    width: float = 1.6

    def __post_init__(self) -> None:
        object.__setattr__(self, "tool", Tool(self.tool))
        object.__setattr__(self, "color", argb(self.color))
        object.__setattr__(self, "width", f32(self.width))


@dataclass(frozen=True)
class Stroke:
    id: str
    points: Tuple[Pt, ...]
    brush: Brush = Brush()
    started: int = 0
    author: Author = Author.USER
    side: Side = Side.FRONT
    qa: str = ""
    kept: bool = True
    line: str = ""
    seam: Optional[float] = None
    folded: bool = False

    def __post_init__(self) -> None:
        points = tuple(self.points)
        if not points:
            raise ValueError("Stroke requires at least one point")
        if not all(isinstance(p, Pt) for p in points):
            raise TypeError("Stroke points must be Pt instances")
        object.__setattr__(self, "points", points)
        object.__setattr__(self, "brush", self.brush if isinstance(self.brush, Brush) else Brush(*self.brush))
        object.__setattr__(self, "started", _int_in_range(self.started, 64, "Stroke.started"))
        object.__setattr__(self, "author", Author(self.author))
        object.__setattr__(self, "side", Side(self.side))
        object.__setattr__(self, "qa", str(self.qa))
        object.__setattr__(self, "kept", bool(self.kept))
        object.__setattr__(self, "line", str(self.line))
        if self.seam is not None:
            anchor = f32(self.seam)
            if not 0.0 < anchor < PAGE_H:
                raise ValueError("invalid strip anchor")
            object.__setattr__(self, "seam", anchor)
        elif self.folded:
            raise ValueError("a base stroke cannot be folded")
        object.__setattr__(self, "folded", bool(self.folded))

    @property
    def box(self) -> Box:
        pts = self.points
        box = Box(
            min(p.x for p in pts),
            min(p.y for p in pts),
            max(p.x for p in pts),
            max(p.y for p in pts),
        )
        return box.pad(self.brush.width / 2.0)


@dataclass(frozen=True)
class Obj:
    id: str
    kind: str
    box: Box
    body: str
    author: Author = Author.USER
    side: Side = Side.FRONT
    qa: str = ""
    kept: bool = True
    seam: Optional[float] = None
    folded: bool = False
    source: str = ""

    def __post_init__(self) -> None:
        if not isinstance(self.box, Box):
            raise TypeError("Obj.box must be a Box")
        if self.seam is not None:
            object.__setattr__(self, "seam", f32(self.seam))
        object.__setattr__(self, "author", Author(self.author))
        object.__setattr__(self, "side", Side(self.side))
        object.__setattr__(self, "kind", str(self.kind))
        object.__setattr__(self, "body", str(self.body))
        object.__setattr__(self, "qa", str(self.qa))
        object.__setattr__(self, "kept", bool(self.kept))
        object.__setattr__(self, "folded", bool(self.folded))
        object.__setattr__(self, "source", str(self.source))


Item = Union[Stroke, Obj]


@dataclass(frozen=True)
class QA:
    id: str
    target: str
    calls: str


@dataclass(frozen=True)
class Edit:
    put: Tuple[Item, ...] = ()
    remove: Tuple[str, ...] = ()
    answer: Optional[QA] = None
    action: str = "edit"
    time: int = 0

    def __post_init__(self) -> None:
        put = tuple(self.put)
        if not all(isinstance(i, (Stroke, Obj)) for i in put):
            raise TypeError("Edit.put must contain Stroke or Obj items")
        object.__setattr__(self, "put", put)
        object.__setattr__(self, "remove", tuple(str(i) for i in self.remove))
        if self.answer is not None and not isinstance(self.answer, QA):
            raise TypeError("Edit.answer must be a QA or None")
        object.__setattr__(self, "action", str(self.action))
        object.__setattr__(self, "time", _int_in_range(self.time, 64, "Edit.time"))


@dataclass(frozen=True)
class Page:
    items: Tuple[Item, ...] = ()
    answers: Tuple[QA, ...] = ()

    def __post_init__(self) -> None:
        object.__setattr__(self, "items", tuple(self.items))
        object.__setattr__(self, "answers", tuple(self.answers))

    def apply(self, edit: Edit) -> "Page":
        replaced = set(edit.remove)
        replaced.update(item.id for item in edit.put)
        items = tuple(i for i in self.items if i.id not in replaced) + tuple(edit.put)
        answers = self.answers + ((edit.answer,) if edit.answer is not None else ())
        return Page(items, answers)

    def visible(self, side: Side, mine: bool = False) -> Tuple[Item, ...]:
        side = Side(side)
        return tuple(
            i for i in self.items if i.side == side and (not mine or i.author == Author.USER)
        )

    def exportable(self) -> Tuple[Item, ...]:
        return tuple(i for i in self.visible(Side.FRONT) if i.kept)


def replay(edits: Iterable[Edit]) -> Page:
    page = Page()
    for edit in edits:
        page = page.apply(edit)
    return page


# --------------------------------------------------------------------------- #
# JSON representation (used by the sgp export tool)
# --------------------------------------------------------------------------- #


def _enum_from_json(enum_cls, value: Any):
    if isinstance(value, str):
        try:
            return enum_cls[value.upper()]
        except KeyError:
            raise ValueError(f"unknown {enum_cls.__name__}: {value!r}") from None
    if isinstance(value, bool):
        raise ValueError(f"invalid {enum_cls.__name__}: {value!r}")
    if isinstance(value, int):
        try:
            return enum_cls(value)
        except ValueError:
            raise ValueError(f"unknown {enum_cls.__name__}: {value!r}") from None
    raise ValueError(f"invalid {enum_cls.__name__}: {value!r}")


def pt_to_json(p: Pt) -> Dict[str, Any]:
    return {
        "x": f32_json(p.x),
        "y": f32_json(p.y),
        "pressure": f32_json(p.pressure),
        "tilt": f32_json(p.tilt),
        "ms": p.ms,
    }


def pt_from_json(d: Mapping[str, Any]) -> Pt:
    return Pt(
        float(d["x"]),
        float(d["y"]),
        d.get("pressure", 0.5),
        d.get("tilt", 0.0),
        d.get("ms", 0),
    )


def box_to_json(b: Box) -> Dict[str, Any]:
    return {
        "left": f32_json(b.left),
        "top": f32_json(b.top),
        "right": f32_json(b.right),
        "bottom": f32_json(b.bottom),
    }


def box_from_json(d: Mapping[str, Any]) -> Box:
    return Box(float(d["left"]), float(d["top"]), float(d["right"]), float(d["bottom"]))


def brush_to_json(b: Brush) -> Dict[str, Any]:
    return {
        "tool": b.tool.name,
        "color": color_hex(b.color),
        "width": f32_json(b.width),
    }


def brush_from_json(d: Mapping[str, Any]) -> Brush:
    tool = _enum_from_json(Tool, d.get("tool", "PEN"))
    color = color_from_json(d.get("color", color_hex(DEFAULT_COLOR)))
    width = float(d.get("width", 1.6))
    return Brush(tool, color, width)


def stroke_to_json(s: Stroke) -> Dict[str, Any]:
    doc = {
        "type": "stroke",
        "id": s.id,
        "box": box_to_json(s.box),
        "author": s.author.name,
        "side": s.side.name,
        "qa": s.qa,
        "kept": s.kept,
        "points": [pt_to_json(p) for p in s.points],
        "brush": brush_to_json(s.brush),
        "started": s.started,
        "line": s.line,
    }
    # Keep the JSON shape of legacy base strokes exactly as it was.
    if s.seam is not None:
        doc.update(seam=f32_json(s.seam), folded=s.folded)
    return doc


def obj_to_json(o: Obj) -> Dict[str, Any]:
    return {
        "type": "obj",
        "id": o.id,
        "kind": o.kind,
        "box": box_to_json(o.box),
        "body": o.body,
        "author": o.author.name,
        "side": o.side.name,
        "qa": o.qa,
        "kept": o.kept,
        "seam": None if o.seam is None else f32_json(o.seam),
        "folded": o.folded,
        "source": o.source,
    }


def item_to_json(item: Item) -> Dict[str, Any]:
    if isinstance(item, Stroke):
        return stroke_to_json(item)
    if isinstance(item, Obj):
        return obj_to_json(item)
    raise TypeError(f"not an Item: {item!r}")


def item_from_json(d: Mapping[str, Any]) -> Item:
    kind = d.get("type")
    if kind == "stroke":
        return Stroke(
            id=str(d["id"]),
            points=tuple(pt_from_json(p) for p in d.get("points", ())),
            brush=brush_from_json(d.get("brush", {})),
            started=int(d.get("started", 0)),
            author=_enum_from_json(Author, d.get("author", "USER")),
            side=_enum_from_json(Side, d.get("side", "FRONT")),
            qa=str(d.get("qa", "")),
            kept=bool(d.get("kept", True)),
            line=str(d.get("line", "")),
            seam=d.get("seam"),
            folded=d.get("folded", False),
        )
    if kind == "obj":
        seam = d.get("seam")
        return Obj(
            id=str(d["id"]),
            kind=str(d["kind"]),
            box=box_from_json(d["box"]),
            body=str(d["body"]),
            author=_enum_from_json(Author, d.get("author", "USER")),
            side=_enum_from_json(Side, d.get("side", "FRONT")),
            qa=str(d.get("qa", "")),
            kept=bool(d.get("kept", True)),
            seam=None if seam is None else float(seam),
            folded=bool(d.get("folded", False)),
            source=str(d.get("source", "")),
        )
    raise ValueError(f"unknown item type: {kind!r}")


def qa_to_json(q: QA) -> Dict[str, Any]:
    return {"id": q.id, "target": q.target, "calls": q.calls}


def qa_from_json(d: Mapping[str, Any]) -> QA:
    return QA(id=str(d["id"]), target=str(d["target"]), calls=str(d["calls"]))


def edit_to_json(e: Edit) -> Dict[str, Any]:
    return {
        "action": e.action,
        "time": e.time,
        "put": [item_to_json(i) for i in e.put],
        "remove": list(e.remove),
        "answer": None if e.answer is None else qa_to_json(e.answer),
    }


def edit_from_json(d: Mapping[str, Any]) -> Edit:
    answer = d.get("answer")
    return Edit(
        put=tuple(item_from_json(i) for i in d.get("put", ())),
        remove=tuple(d.get("remove", ())),
        answer=None if answer is None else qa_from_json(answer),
        action=str(d.get("action", "edit")),
        time=int(d.get("time", 0)),
    )


def page_to_json(p: Page) -> Dict[str, Any]:
    return {
        "items": [item_to_json(i) for i in p.items],
        "answers": [qa_to_json(a) for a in p.answers],
    }


def page_from_json(d: Mapping[str, Any]) -> Page:
    return Page(
        items=tuple(item_from_json(i) for i in d.get("items", ())),
        answers=tuple(qa_from_json(a) for a in d.get("answers", ())),
    )
