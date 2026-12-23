"""SGP v1 page-log wire codec, following ``store/FORMAT.md`` exactly.

Reading is the primary use: the tool reports a truncatable tail and still
returns every complete frame in the prefix.  Existing page logs are never
modified here.  ``build_sgp_bytes`` only assembles brand-new synthetic sample
files from an edit list.
"""

from __future__ import annotations

import struct
import zlib
from dataclasses import dataclass
from pathlib import Path
from typing import Any, List, Optional, Tuple, Union

from .scene import (
    Author,
    Box,
    Brush,
    Edit,
    Item,
    Obj,
    Pt,
    QA,
    Side,
    Stroke,
    Tool,
)

__all__ = [
    "MAGIC",
    "SNAPSHOT_MAGIC",
    "MAX_PAYLOAD",
    "SgpFormatError",
    "ReadResult",
    "encode_varuint",
    "encode_edit",
    "decode_edit",
    "frame_bytes",
    "build_sgp_bytes",
    "read_sgp_bytes",
    "read_sgp_file",
]

MAGIC = b"SGP1\r\n\x1a\n"
SNAPSHOT_MAGIC = b"SGS1\r\n\x1a\n"
MAX_PAYLOAD = 67_108_864

_STROKE = 1
_OBJECT = 2
_STRIP_STROKE = 3
_AUTHOR_CODES = {0: Author.USER, 1: Author.AI}
_SIDE_CODES = {0: Side.FRONT, 1: Side.BACK}
_TOOL_CODES = {int(t): t for t in Tool}


class SgpFormatError(ValueError):
    """Malformed SGP container or payload (the original file must be kept)."""


# --------------------------------------------------------------------------- #
# Primitive encoding
# --------------------------------------------------------------------------- #


def encode_varuint(value: int) -> bytes:
    """Minimal 32-bit unsigned LEB128 (low 7 bits first)."""
    if isinstance(value, bool) or not isinstance(value, int) or not 0 <= value <= 0xFFFFFFFF:
        raise ValueError(f"varuint out of range: {value!r}")
    out = bytearray()
    while True:
        byte = value & 0x7F
        value >>= 7
        if value:
            out.append(byte | 0x80)
        else:
            out.append(byte)
            return bytes(out)


class _Writer:
    __slots__ = ("buf",)

    def __init__(self) -> None:
        self.buf = bytearray()

    def u8(self, value: int) -> None:
        if not 0 <= value <= 0xFF:
            raise ValueError(f"u8 out of range: {value!r}")
        self.buf.append(value)

    def bool(self, value: bool) -> None:
        self.buf.append(1 if value else 0)

    def i32(self, value: int) -> None:
        self.buf += struct.pack("<i", value)

    def i64(self, value: int) -> None:
        self.buf += struct.pack("<q", value)

    def u32(self, value: int) -> None:
        self.buf += struct.pack("<I", value)

    def f32(self, value: float) -> None:
        self.buf += struct.pack("<f", float(value))

    def varuint(self, value: int) -> None:
        self.buf += encode_varuint(value)

    def string(self, value: str) -> None:
        raw = value.encode("utf-8")
        self.varuint(len(raw))
        self.buf += raw


class _Reader:
    __slots__ = ("data", "pos", "end")

    def __init__(self, data: bytes) -> None:
        self.data = data
        self.pos = 0
        self.end = len(data)

    def remaining(self) -> int:
        return self.end - self.pos

    def _take(self, n: int) -> bytes:
        if n < 0 or self.pos + n > self.end:
            raise SgpFormatError("payload truncated")
        start = self.pos
        self.pos += n
        return self.data[start : start + n]

    def u8(self) -> int:
        return self._take(1)[0]

    def bool(self) -> bool:
        b = self.u8()
        if b not in (0, 1):
            raise SgpFormatError(f"invalid bool byte: {b}")
        return b == 1

    def i32(self) -> int:
        return struct.unpack_from("<i", self._take(4))[0]

    def u32(self) -> int:
        return struct.unpack_from("<I", self._take(4))[0]

    def i64(self) -> int:
        return struct.unpack_from("<q", self._take(8))[0]

    def f32(self) -> float:
        return struct.unpack_from("<f", self._take(4))[0]

    def varuint(self) -> int:
        """Strict decoder: at most 5 bytes, no overflow, minimal encoding."""
        result = 0
        shift = 0
        count = 0
        while True:
            if self.pos >= self.end:
                raise SgpFormatError("truncated varuint")
            byte = self.data[self.pos]
            self.pos += 1
            count += 1
            if count > 5 or (count == 5 and byte > 0x0F):
                raise SgpFormatError("varuint overflows 32 bits")
            result |= (byte & 0x7F) << shift
            if not byte & 0x80:
                if count > 1 and byte == 0:
                    raise SgpFormatError("non-minimal varuint encoding")
                return result
            shift += 7

    def string(self) -> str:
        n = self.varuint()
        raw = self._take(n)
        try:
            return raw.decode("utf-8")
        except UnicodeDecodeError as exc:
            raise SgpFormatError(f"invalid UTF-8 string: {exc}") from None

    def vector_count(self, min_item_bytes: int = 1) -> int:
        count = self.varuint()
        if count * min_item_bytes > self.remaining():
            raise SgpFormatError("vector length exceeds payload bytes")
        return count


# --------------------------------------------------------------------------- #
# Point delta encoding
# --------------------------------------------------------------------------- #


def _f32_bits(value: float) -> int:
    return struct.unpack("<I", struct.pack("<f", float(value)))[0]


def _bits_f32(bits: int) -> float:
    return struct.unpack("<f", struct.pack("<I", bits))[0]


def _zigzag32(value: int) -> int:
    """value is a signed 32-bit int; returns unsigned ZigZag code."""
    return ((value << 1) ^ (value >> 31)) & 0xFFFFFFFF


def _unzigzag32(code: int) -> int:
    return (code >> 1) ^ -(code & 1)


def _encode_points(w: _Writer, points: Tuple[Pt, ...]) -> None:
    w.varuint(len(points))
    prev_bits = [0, 0, 0, 0]
    prev_ms = 0
    for p in points:
        values = (p.x, p.y, p.pressure, p.tilt)
        for i, value in enumerate(values):
            bits = _f32_bits(value)
            w.varuint(bits ^ prev_bits[i])
            prev_bits[i] = bits
        current = p.ms & 0xFFFFFFFF
        delta = (current - prev_ms) & 0xFFFFFFFF
        signed = delta - 0x1_0000_0000 if delta >= 0x8000_0000 else delta
        w.varuint(_zigzag32(signed))
        prev_ms = current


def _decode_points(r: _Reader) -> Tuple[Pt, ...]:
    count = r.varuint()
    if count == 0:
        raise SgpFormatError("stroke point vector is empty")
    if count * 5 > r.remaining():
        raise SgpFormatError("point vector length exceeds payload bytes")
    prev_bits = [0, 0, 0, 0]
    prev_ms = 0
    points: List[Pt] = []
    for _ in range(count):
        bits = []
        for i in range(4):
            bits.append(prev_bits[i] ^ r.varuint())
        for i in range(4):
            prev_bits[i] = bits[i]
        z = r.varuint()
        delta = _unzigzag32(z)
        current = (prev_ms + delta) & 0xFFFFFFFF
        ms = current - 0x1_0000_0000 if current >= 0x8000_0000 else current
        prev_ms = current
        points.append(Pt(_bits_f32(bits[0]), _bits_f32(bits[1]), _bits_f32(bits[2]), _bits_f32(bits[3]), ms))
    return tuple(points)


# --------------------------------------------------------------------------- #
# Edit payload encoding
# --------------------------------------------------------------------------- #


def _encode_item(w: _Writer, item: Item) -> None:
    if isinstance(item, Stroke):
        w.u8(_STROKE if item.seam is None else _STRIP_STROKE)
        w.string(item.id)
        w.u8(int(item.author))
        w.u8(int(item.side))
        w.string(item.qa)
        w.bool(item.kept)
        # stroke body
        w.i64(item.started)
        w.u8(int(item.brush.tool))
        w.i32(item.brush.color)
        w.f32(item.brush.width)
        w.string(item.line)
        if item.seam is not None:
            w.f32(item.seam)
            w.bool(item.folded)
        _encode_points(w, item.points)
    elif isinstance(item, Obj):
        w.u8(_OBJECT)
        w.string(item.id)
        w.u8(int(item.author))
        w.u8(int(item.side))
        w.string(item.qa)
        w.bool(item.kept)
        # obj body
        w.string(item.kind)
        w.f32(item.box.left)
        w.f32(item.box.top)
        w.f32(item.box.right)
        w.f32(item.box.bottom)
        w.string(item.body)
        if item.seam is None:
            w.bool(False)
        else:
            w.bool(True)
            w.f32(item.seam)
        w.bool(item.folded)
        w.string(item.source)
    else:
        raise TypeError(f"not an Item: {item!r}")


def _decode_item(r: _Reader) -> Item:
    tag = r.u8()
    if tag not in (_STROKE, _OBJECT, _STRIP_STROKE):
        raise SgpFormatError(f"unknown item tag: {tag}")
    item_id = r.string()
    author_code = r.u8()
    if author_code not in _AUTHOR_CODES:
        raise SgpFormatError(f"unknown author code: {author_code}")
    side_code = r.u8()
    if side_code not in _SIDE_CODES:
        raise SgpFormatError(f"unknown side code: {side_code}")
    qa = r.string()
    kept = r.bool()
    if tag in (_STROKE, _STRIP_STROKE):
        started = r.i64()
        tool_code = r.u8()
        if tool_code not in _TOOL_CODES:
            raise SgpFormatError(f"unknown tool code: {tool_code}")
        color = r.i32()
        width = r.f32()
        line = r.string()
        seam = r.f32() if tag == _STRIP_STROKE else None
        folded = r.bool() if tag == _STRIP_STROKE else False
        points = _decode_points(r)
        return Stroke(
            id=item_id,
            points=points,
            brush=Brush(_TOOL_CODES[tool_code], color, width),
            started=started,
            author=_AUTHOR_CODES[author_code],
            side=_SIDE_CODES[side_code],
            qa=qa,
            kept=kept,
            line=line,
            seam=seam,
            folded=folded,
        )
    kind = r.string()
    left = r.f32()
    top = r.f32()
    right = r.f32()
    bottom = r.f32()
    body = r.string()
    seam = r.f32() if r.bool() else None
    folded = r.bool()
    source = r.string()
    return Obj(
        id=item_id,
        kind=kind,
        box=Box(left, top, right, bottom),
        body=body,
        author=_AUTHOR_CODES[author_code],
        side=_SIDE_CODES[side_code],
        qa=qa,
        kept=kept,
        seam=seam,
        folded=folded,
        source=source,
    )


def encode_edit(edit: Edit) -> bytes:
    """Encode one ``Edit`` payload (no frame header, no CRC)."""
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
        w.bool(False)
    else:
        w.bool(True)
        w.string(edit.answer.id)
        w.string(edit.answer.target)
        w.string(edit.answer.calls)
    return bytes(w.buf)


def _decode_edit_payload(payload: bytes) -> Edit:
    r = _Reader(payload)
    action = r.string()
    time = r.i64()
    put_count = r.vector_count(min_item_bytes=6)
    put = tuple(_decode_item(r) for _ in range(put_count))
    remove_count = r.vector_count(min_item_bytes=1)
    remove = tuple(r.string() for _ in range(remove_count))
    answer: Optional[QA] = None
    if r.bool():
        qa_id = r.string()
        target = r.string()
        calls = r.string()
        answer = QA(qa_id, target, calls)
    if r.remaining() != 0:
        raise SgpFormatError(f"{r.remaining()} trailing byte(s) in Edit payload")
    return Edit(put=put, remove=remove, answer=answer, action=action, time=time)


def decode_edit(payload: bytes) -> Edit:
    """Decode one Edit payload, rejecting malformed data or trailing bytes."""
    try:
        return _decode_edit_payload(payload)
    except SgpFormatError:
        raise
    except (ValueError, TypeError, OverflowError) as exc:
        raise SgpFormatError(f"undecodable Edit payload: {exc}") from None


# --------------------------------------------------------------------------- #
# Frames and files
# --------------------------------------------------------------------------- #


def frame_bytes(payload: bytes) -> bytes:
    """One SGP frame: u32 length, u32 length XOR ~0, payload, u32 CRC-32."""
    n = len(payload)
    if not 1 <= n <= MAX_PAYLOAD:
        raise ValueError(f"frame payload length out of range: {n}")
    crc = zlib.crc32(payload) & 0xFFFFFFFF
    return struct.pack("<II", n, n ^ 0xFFFFFFFF) + payload + struct.pack("<I", crc)


def build_sgp_bytes(edits: Tuple[Edit, ...] | List[Edit]) -> bytes:
    """Assemble a complete new SGP file from edits (generator use only)."""
    out = bytearray(MAGIC)
    for edit in edits:
        out += frame_bytes(encode_edit(edit))
    return bytes(out)


@dataclass(frozen=True)
class ReadResult:
    """Read-only view of an SGP file.

    status:
      ``empty``            zero-byte file (empty page)
      ``signature_prefix`` strict prefix of the 8-byte signature -> empty page
      ``ok``               complete prefix ends at EOF
      ``tail``             complete prefix + truncatable incomplete tail
    """

    edits: Tuple[Edit, ...]
    status: str
    file_bytes: int
    good_bytes: int
    tail_bytes: int
    tail_reason: str = ""


def read_sgp_bytes(data: bytes) -> ReadResult:
    """Parse an SGP file bytes; return the complete prefix and tail report.

    Raises SgpFormatError for unknown signature, complete-header length check
    failure, non-final CRC mismatch, or a CRC-valid payload that cannot be
    decoded.  In those cases the caller keeps the original file untouched.
    """
    data = bytes(data)
    total = len(data)
    if total == 0:
        return ReadResult((), "empty", 0, 0, 0, "")

    if total < len(MAGIC):
        if data == MAGIC[:total]:
            return ReadResult((), "signature_prefix", total, 0, total, "strict prefix of file signature")
        raise SgpFormatError("unknown file signature")

    if data[: len(MAGIC)] != MAGIC:
        raise SgpFormatError("unknown file signature")

    edits: List[Edit] = []
    pos = len(MAGIC)
    tail_reason = ""
    while pos < total:
        if total - pos < 8:
            tail_reason = "short frame header"
            break
        n, n_check = struct.unpack_from("<II", data, pos)
        if (n ^ 0xFFFFFFFF) != n_check:
            raise SgpFormatError(f"frame length check failed at offset {pos}")
        if not 1 <= n <= MAX_PAYLOAD:
            raise SgpFormatError(f"frame payload length out of range at offset {pos}: {n}")
        frame_end = pos + 8 + n + 4
        if frame_end > total:
            tail_reason = "declared frame data exceeds file size"
            break
        payload = data[pos + 8 : pos + 8 + n]
        crc = struct.unpack_from("<I", data, pos + 8 + n)[0]
        if (zlib.crc32(payload) & 0xFFFFFFFF) != crc:
            if frame_end == total:
                tail_reason = "final frame CRC mismatch"
                break
            raise SgpFormatError(f"non-final frame CRC mismatch at offset {pos}")
        try:
            edit = decode_edit(payload)
        except SgpFormatError as exc:
            raise SgpFormatError(f"frame at offset {pos}: {exc}") from None
        edits.append(edit)
        pos = frame_end

    if tail_reason:
        return ReadResult(tuple(edits), "tail", total, pos, total - pos, tail_reason)
    return ReadResult(tuple(edits), "ok", total, pos, 0, "")


def read_sgp_file(path: Union[str, Path]) -> Tuple[ReadResult, bytes]:
    """Read a file read-only; returns (result, raw bytes)."""
    data = Path(path).read_bytes()
    return read_sgp_bytes(data), data
