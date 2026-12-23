"""Independent SGP v1 wire decoder (verifier side).

Written from ``store/FORMAT.md`` only; shares no code with ``tools/sgp`` and
never writes to a source ``.sgp`` file.  ``parse`` returns every complete
frame plus a tail report, mirroring the truncation rules of the format:

* empty file                      -> status ``empty`` (empty page)
* strict prefix of the signature  -> status ``signature_prefix``
* short frame header / declared data beyond EOF / final-frame CRC mismatch
                                  -> status ``tail`` (complete prefix kept)
* unknown signature, length-check failure, non-final CRC mismatch, or a
  CRC-valid payload that cannot be decoded -> :class:`FormatError`
"""

from __future__ import annotations

import hashlib
import struct
import zlib
from dataclasses import dataclass
from typing import List, Optional, Sequence, Tuple, Union

MAGIC = b"SGP1\r\n\x1a\n"
SNAPSHOT_MAGIC = b"SGS1\r\n\x1a\n"
MAX_PAYLOAD = 67_108_864

AUTHOR_NAMES = ("USER", "AI")
SIDE_NAMES = ("FRONT", "BACK")
TOOL_NAMES = ("PEN", "HIGHLIGHTER", "ERASER", "LASSO", "PAN", "PARTIAL")
USER, AI = 0, 1
FRONT, BACK = 0, 1
PEN = 0


class FormatError(ValueError):
    """Malformed SGP container or payload; the source file must be kept as is."""


# --------------------------------------------------------------------------- #
# Model
# --------------------------------------------------------------------------- #


@dataclass(frozen=True)
class Point:
    x: float
    y: float
    pressure: float
    tilt: float
    ms: int


@dataclass(frozen=True)
class Stroke:
    id: str
    author: int
    side: int
    qa: str
    kept: bool
    started: int
    tool: int
    color: int  # signed 32-bit ARGB, as stored
    width: float
    line: str
    points: Tuple[Point, ...]
    seam: Optional[float] = None
    folded: bool = False

    @property
    def tag(self) -> str:
        return "stroke"

    def box(self) -> Tuple[float, float, float, float]:
        half = self.width / 2
        xs = [p.x for p in self.points]
        ys = [p.y for p in self.points]
        return (min(xs) - half, min(ys) - half, max(xs) + half, max(ys) + half)


@dataclass(frozen=True)
class Obj:
    id: str
    author: int
    side: int
    qa: str
    kept: bool
    kind: str
    left: float
    top: float
    right: float
    bottom: float
    body: str
    seam: Optional[float]
    folded: bool
    source: str

    @property
    def tag(self) -> str:
        return "obj"

    def box(self) -> Tuple[float, float, float, float]:
        return (self.left, self.top, self.right, self.bottom)


Item = Union[Stroke, Obj]


@dataclass(frozen=True)
class QA:
    id: str
    target: str
    calls: str


@dataclass(frozen=True)
class Edit:
    action: str
    time: int
    put: Tuple[Item, ...]
    remove: Tuple[str, ...]
    answer: Optional[QA]


@dataclass(frozen=True)
class Frame:
    index: int
    offset: int  # first byte of the frame (its u32 length field)
    length: int  # payload byte count
    crc: int
    payload_sha256: str
    payload: bytes
    edit: Edit

    @property
    def end(self) -> int:
        return self.offset + 8 + self.length + 4

    @property
    def span(self) -> int:
        return self.end - self.offset


@dataclass(frozen=True)
class Tail:
    offset: int
    bytes: int
    reason: str


@dataclass(frozen=True)
class Log:
    size: int
    sha256: str
    status: str  # empty | signature_prefix | ok | tail
    frames: Tuple[Frame, ...]
    good_bytes: int
    tail: Optional[Tail]

    @property
    def frame_ends(self) -> Tuple[int, ...]:
        return tuple(f.end for f in self.frames)


# --------------------------------------------------------------------------- #
# Decoder
# --------------------------------------------------------------------------- #


class _Cursor:
    __slots__ = ("data", "pos")

    def __init__(self, data: bytes) -> None:
        self.data = data
        self.pos = 0

    @property
    def left(self) -> int:
        return len(self.data) - self.pos

    def take(self, n: int) -> bytes:
        if n < 0 or n > self.left:
            raise FormatError(f"payload truncated at byte {self.pos}: need {n}, have {self.left}")
        chunk = self.data[self.pos : self.pos + n]
        self.pos += n
        return chunk

    def u8(self) -> int:
        return self.take(1)[0]

    def flag(self) -> bool:
        at = self.pos
        byte = self.u8()
        if byte not in (0, 1):
            raise FormatError(f"bool byte {byte} at byte {at} is not 0 or 1")
        return byte == 1

    def i32(self) -> int:
        return struct.unpack("<i", self.take(4))[0]

    def i64(self) -> int:
        return struct.unpack("<q", self.take(8))[0]

    def f32(self) -> float:
        return struct.unpack("<f", self.take(4))[0]

    def varuint(self) -> int:
        """Minimal 32-bit unsigned LEB128; at most five bytes, last group <= 0x0f."""
        value = 0
        for index in range(5):
            at = self.pos
            byte = self.u8()
            group = byte & 0x7F
            if index == 4 and group > 0x0F:
                raise FormatError(f"varuint exceeds 32 bits at byte {at}")
            value |= group << (7 * index)
            if not byte & 0x80:
                if index and group == 0:
                    raise FormatError(f"non-minimal varuint ending at byte {at}")
                return value
        raise FormatError(f"varuint exceeds 32 bits at byte {self.pos}")

    def string(self) -> str:
        at = self.pos
        size = self.varuint()
        raw = self.take(size)
        try:
            return raw.decode("utf-8")
        except UnicodeDecodeError as exc:
            raise FormatError(f"invalid UTF-8 string at byte {at}: {exc}") from None

    def count(self, min_bytes: int, what: str) -> int:
        at = self.pos
        count = self.varuint()
        if count * min_bytes > self.left:
            raise FormatError(f"{what} count {count} at byte {at} exceeds remaining payload ({self.left} bytes)")
        return count


def _enum(code: int, names: Sequence[str], what: str, at: int) -> int:
    if not 0 <= code < len(names):
        raise FormatError(f"unknown {what} code {code} at byte {at}")
    return code


def _decode_points(c: _Cursor) -> Tuple[Point, ...]:
    count = c.count(5, "point")
    if count == 0:
        raise FormatError("stroke point vector is empty")
    previous = [0, 0, 0, 0]
    previous_ms = 0
    points: List[Point] = []
    for _ in range(count):
        bits = [previous[i] ^ c.varuint() for i in range(4)]
        previous = bits
        code = c.varuint()
        delta = (code >> 1) ^ -(code & 1)
        current = (previous_ms + delta) & 0xFFFFFFFF
        ms = current - 0x1_0000_0000 if current >= 0x8000_0000 else current
        previous_ms = current
        x, y, pressure, tilt = struct.unpack("<4f", struct.pack("<4I", *bits))
        points.append(Point(x, y, pressure, tilt, ms))
    return tuple(points)


def _decode_item(c: _Cursor) -> Item:
    at = c.pos
    tag = c.u8()
    if tag not in (1, 2, 3):
        raise FormatError(f"unknown item tag {tag} at byte {at}")
    item_id = c.string()
    author = _enum(c.u8(), AUTHOR_NAMES, "author", c.pos - 1)
    side = _enum(c.u8(), SIDE_NAMES, "side", c.pos - 1)
    qa = c.string()
    kept = c.flag()
    if tag in (1, 3):
        started = c.i64()
        tool = _enum(c.u8(), TOOL_NAMES, "tool", c.pos - 1)
        color = c.i32()
        width = c.f32()
        line = c.string()
        seam = c.f32() if tag == 3 else None
        if seam is not None and not 0 < seam < 842:
            raise FormatError(f"invalid strip anchor at byte {c.pos - 4}")
        folded = c.flag() if tag == 3 else False
        points = _decode_points(c)
        return Stroke(item_id, author, side, qa, kept, started, tool, color, width, line, points, seam, folded)
    kind = c.string()
    left = c.f32()
    top = c.f32()
    right = c.f32()
    bottom = c.f32()
    body = c.string()
    seam = c.f32() if c.flag() else None
    folded = c.flag()
    source = c.string()
    return Obj(item_id, author, side, qa, kept, kind, left, top, right, bottom, body, seam, folded, source)


def decode_edit(payload: bytes) -> Edit:
    """Decode one Edit payload; the whole payload must be consumed exactly."""
    c = _Cursor(bytes(payload))
    action = c.string()
    time = c.i64()
    put = tuple(_decode_item(c) for _ in range(c.count(6, "put item")))
    remove = tuple(c.string() for _ in range(c.count(1, "remove id")))
    answer: Optional[QA] = None
    if c.flag():
        answer = QA(c.string(), c.string(), c.string())
    if c.left:
        raise FormatError(f"{c.left} trailing byte(s) in Edit payload at byte {c.pos}")
    return Edit(action, time, put, remove, answer)


def _frame_payload(data: bytes, pos: int) -> Optional[Tuple[bytes, int, int]]:
    """Decode the frame starting at ``pos``; ``None`` means a truncatable tail."""
    total = len(data)
    if total - pos < 8:
        return None
    length, complement = struct.unpack_from("<II", data, pos)
    if (length ^ 0xFFFFFFFF) != complement:
        raise FormatError(f"frame length complement mismatch at byte {pos}")
    if not 1 <= length <= MAX_PAYLOAD:
        raise FormatError(f"frame payload length {length} out of range at byte {pos}")
    end = pos + 8 + length + 4
    if end > total:
        return None
    payload = data[pos + 8 : pos + 8 + length]
    crc = struct.unpack_from("<I", data, pos + 8 + length)[0]
    if (zlib.crc32(payload) & 0xFFFFFFFF) != crc:
        if end == total:
            return None
        raise FormatError(f"non-final frame CRC mismatch at byte {pos}")
    return payload, crc, end


def _tail_reason(data: bytes, pos: int) -> str:
    total = len(data)
    if total - pos < 8:
        return "short frame header"
    length, _ = struct.unpack_from("<II", data, pos)
    if pos + 8 + length + 4 > total:
        return "declared frame data exceeds file size"
    return "final frame CRC mismatch"


def parse(data: bytes) -> Log:
    """Parse an SGP file image; raise :class:`FormatError` on unreadable input."""
    data = bytes(data)
    total = len(data)
    digest = hashlib.sha256(data).hexdigest()
    if total == 0:
        return Log(0, digest, "empty", (), 0, None)
    if total < len(MAGIC):
        if data == MAGIC[:total]:
            return Log(total, digest, "signature_prefix", (), 0, Tail(0, total, "strict prefix of file signature"))
        raise FormatError("unknown file signature")
    if data[: len(MAGIC)] != MAGIC:
        raise FormatError("unknown file signature")

    frames: List[Frame] = []
    pos = len(MAGIC)
    while pos < total:
        decoded = _frame_payload(data, pos)
        if decoded is None:
            reason = _tail_reason(data, pos)
            return Log(total, digest, "tail", tuple(frames), pos, Tail(pos, total - pos, reason))
        payload, crc, end = decoded
        try:
            edit = decode_edit(payload)
        except FormatError as exc:
            raise FormatError(f"frame at byte {pos}: {exc}") from None
        frames.append(Frame(len(frames), pos, len(payload), crc, hashlib.sha256(payload).hexdigest(), payload, edit))
        pos = end
    return Log(total, digest, "ok", tuple(frames), pos, None)


# --------------------------------------------------------------------------- #
# Canonical encoder (re-encode check + synthetic fixtures)
# --------------------------------------------------------------------------- #


def _varuint(value: int) -> bytes:
    if isinstance(value, bool) or not isinstance(value, int) or not 0 <= value <= 0xFFFFFFFF:
        raise ValueError(f"varuint out of range: {value!r}")
    out = bytearray()
    while True:
        chunk = value & 0x7F
        value >>= 7
        if value:
            out.append(chunk | 0x80)
        else:
            out.append(chunk)
            return bytes(out)


class _Writer:
    __slots__ = ("parts",)

    def __init__(self) -> None:
        self.parts: List[bytes] = []

    def raw(self, chunk: bytes) -> None:
        self.parts.append(chunk)

    def u8(self, value: int) -> None:
        self.parts.append(bytes((value,)))

    def flag(self, value: bool) -> None:
        self.parts.append(b"\x01" if value else b"\x00")

    def i32(self, value: int) -> None:
        self.parts.append(struct.pack("<i", value))

    def i64(self, value: int) -> None:
        self.parts.append(struct.pack("<q", value))

    def f32(self, value: float) -> None:
        self.parts.append(struct.pack("<f", value))

    def varuint(self, value: int) -> None:
        self.parts.append(_varuint(value))

    def string(self, value: str) -> None:
        raw = value.encode("utf-8")
        self.varuint(len(raw))
        self.raw(raw)

    def bytes(self) -> bytes:
        return b"".join(self.parts)


def _encode_points(w: _Writer, points: Sequence[Point]) -> None:
    if not points:
        raise ValueError("stroke must have at least one point")
    w.varuint(len(points))
    previous = (0, 0, 0, 0)
    previous_ms = 0
    for p in points:
        bits = struct.unpack("<4I", struct.pack("<4f", p.x, p.y, p.pressure, p.tilt))
        for index in range(4):
            w.varuint(bits[index] ^ previous[index])
        previous = bits
        delta = (p.ms - previous_ms) & 0xFFFFFFFF
        signed = delta - 0x1_0000_0000 if delta >= 0x8000_0000 else delta
        w.varuint(((signed << 1) ^ (signed >> 31)) & 0xFFFFFFFF)
        previous_ms = p.ms & 0xFFFFFFFF


def _encode_item(w: _Writer, item: Item) -> None:
    if isinstance(item, Stroke):
        if item.seam is None and item.folded:
            raise FormatError("base stroke cannot be folded")
        w.u8(1 if item.seam is None else 3)
        w.string(item.id)
        w.u8(item.author)
        w.u8(item.side)
        w.string(item.qa)
        w.flag(item.kept)
        w.i64(item.started)
        w.u8(item.tool)
        w.i32(item.color)
        w.f32(item.width)
        w.string(item.line)
        if item.seam is not None:
            anchor = struct.unpack("<f", struct.pack("<f", item.seam))[0]
            if not 0 < anchor < 842:
                raise FormatError("invalid strip anchor")
            w.f32(anchor)
            w.flag(item.folded)
        _encode_points(w, item.points)
    elif isinstance(item, Obj):
        w.u8(2)
        w.string(item.id)
        w.u8(item.author)
        w.u8(item.side)
        w.string(item.qa)
        w.flag(item.kept)
        w.string(item.kind)
        w.f32(item.left)
        w.f32(item.top)
        w.f32(item.right)
        w.f32(item.bottom)
        w.string(item.body)
        if item.seam is None:
            w.flag(False)
        else:
            w.flag(True)
            w.f32(item.seam)
        w.flag(item.folded)
        w.string(item.source)
    else:  # pragma: no cover - guarded by typing
        raise TypeError(f"not an SGP item: {item!r}")


def encode_edit(edit: Edit) -> bytes:
    """Canonical payload bytes for one Edit (no frame header, no CRC)."""
    w = _Writer()
    w.string(edit.action)
    w.i64(edit.time)
    w.varuint(len(edit.put))
    for item in edit.put:
        _encode_item(w, item)
    w.varuint(len(edit.remove))
    for removed in edit.remove:
        w.string(removed)
    if edit.answer is None:
        w.flag(False)
    else:
        w.flag(True)
        w.string(edit.answer.id)
        w.string(edit.answer.target)
        w.string(edit.answer.calls)
    return w.bytes()


def encode_frame(payload: bytes) -> bytes:
    """u32 length, u32 complement, payload, CRC-32/ISO-HDLC."""
    length = len(payload)
    if not 1 <= length <= MAX_PAYLOAD:
        raise ValueError(f"frame payload length out of range: {length}")
    return struct.pack("<II", length, length ^ 0xFFFFFFFF) + payload + struct.pack("<I", zlib.crc32(payload) & 0xFFFFFFFF)


def build_log(edits: Sequence[Edit]) -> bytes:
    """Assemble a brand-new SGP image (synthetic fixtures only)."""
    return MAGIC + b"".join(encode_frame(encode_edit(edit)) for edit in edits)
