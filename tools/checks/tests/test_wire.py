"""Regression tests for the independent SGP v1 decoder."""

from __future__ import annotations

from dataclasses import replace
import hashlib
import struct
import unittest
import zlib

from sgpcheck import wire
from sgpcheck.wire import FRONT, PEN, USER, Edit, FormatError, Obj, Point, QA, Stroke

# --------------------------------------------------------------------------- #
# Hand-computed single-point stroke payload (every byte derived from FORMAT.md)
# --------------------------------------------------------------------------- #
ACTION = b"\x01a"  # string "a"
TIME = b"\x00" * 8  # i64 0
PUT_COUNT = b"\x01"
TAG = b"\x01"  # stroke
ITEM_ID = b"\x01s"  # string "s"
ENUMS = b"\x00\x00"  # author USER, side FRONT
QA_FIELD = b"\x00"  # qa ""
KEPT = b"\x01"
STARTED = b"\x00" * 8  # i64 0
TOOL = b"\x00"  # PEN
COLOR = b"\x00\x00\x00\xff"  # 0xff000000 little endian
WIDTH = b"\x00\x00\x80\x3f"  # 1.0f
LINE = b"\x00"
# point count 1; x=1.0f (0x3f800000) xor 0 -> varuint 80 80 80 fc 03; y=0.0f -> 00;
# pressure=0.5f (0x3f000000) -> varuint 80 80 80 f8 03; tilt=0.0f -> 00; ms delta 0 -> 00
POINTS = b"\x01" + bytes.fromhex("808080fc03") + b"\x00" + bytes.fromhex("808080f803") + b"\x00" + b"\x00"
REMOVE_COUNT = b"\x00"
ANSWER_FLAG = b"\x00"

HAND_PAYLOAD = (
    ACTION + TIME + PUT_COUNT + TAG + ITEM_ID + ENUMS + QA_FIELD + KEPT + STARTED
    + TOOL + COLOR + WIDTH + LINE + POINTS + REMOVE_COUNT + ANSWER_FLAG
)
HAND_EDIT = Edit(
    "a",
    0,
    (Stroke("s", USER, FRONT, "", True, 0, PEN, -0x1000000, 1.0, "", (Point(1.0, 0.0, 0.5, 0.0, 0),)),),
    (),
    None,
)

# Captured from the real Kotlin store (PageLog.append) on 2026-12-22:
#   frame 1: Edit(put=[Stroke("s0001", [Pt(12.5f, 20.25f)], Brush(), started=1797930000000,
#                     author=USER, side=FRONT, qa="", kept=true, line="")], action="edit", time=1797930000000)
#   frame 2: Edit(put=[Obj("o0001", "text", Box(10f, 20f, 30f, 40f), "x")],
#                 answer=QA("a0001", "s0001", "[]"), action="ask", time=1797930000100)
KOTLIN_GOLDEN_HEX = (
    "534750310d0a1a0a3f000000c0ffffff0465646974809efa9ca20100000101057330303031000000"
    "01809efa9ca201000000232323ffcdcccc3f00018080a08a048080888d04808080f803000000008e"
    "2e9f3c43000000bcffffff0361736be49efa9ca20100000102056f30303031000000010474657874"
    "000020410000a0410000f0410000204201780000000001056130303031057330303031025b5d2609"
    "6834"
)


class HandVectorTests(unittest.TestCase):
    def strip_payload(self, anchor, folded):
        return (ACTION + TIME + PUT_COUNT + b"\x03" + ITEM_ID + ENUMS + QA_FIELD + KEPT + STARTED
                + TOOL + COLOR + WIDTH + LINE + struct.pack("<fB", anchor, folded)
                + POINTS + REMOVE_COUNT + ANSWER_FLAG)

    def test_strip_stroke_round_trip_preserves_fold_state_and_tag(self):
        for folded in (False, True):
            raw = self.strip_payload(241.5, folded)
            stroke = replace(HAND_EDIT.put[0], seam=241.5, folded=folded)
            expected = replace(HAND_EDIT, put=(stroke,))
            self.assertEqual(wire.decode_edit(raw), expected)
            self.assertEqual(wire.encode_edit(expected), raw)
        self.assertEqual(wire.encode_edit(HAND_EDIT), HAND_PAYLOAD)

    def test_invalid_strip_position_and_fold_are_rejected(self):
        for invalid in (0, 842, -1, float("nan"), float("inf")):
            with self.assertRaises(FormatError):
                wire.decode_edit(self.strip_payload(invalid, 1))
            with self.assertRaises(FormatError):
                wire.encode_edit(replace(HAND_EDIT, put=(replace(HAND_EDIT.put[0], seam=invalid),)))
        with self.assertRaises(FormatError):
            wire.decode_edit(self.strip_payload(240, 2))
        with self.assertRaises(FormatError):
            wire.encode_edit(replace(HAND_EDIT, put=(replace(HAND_EDIT.put[0], folded=True),)))

    def test_hand_payload_length_and_decode(self):
        self.assertEqual(len(HAND_PAYLOAD), 52)
        self.assertEqual(wire.decode_edit(HAND_PAYLOAD), HAND_EDIT)

    def test_hand_payload_encodes_to_the_same_bytes(self):
        self.assertEqual(wire.encode_edit(HAND_EDIT), HAND_PAYLOAD)

    def test_hand_log_parses_with_one_frame(self):
        data = wire.build_log([HAND_EDIT])
        log = wire.parse(data)
        self.assertEqual(log.status, "ok")
        self.assertEqual(len(log.frames), 1)
        frame = log.frames[0]
        self.assertEqual(frame.offset, 8)
        self.assertEqual(frame.length, 52)
        self.assertEqual(frame.payload, HAND_PAYLOAD)
        self.assertEqual(frame.crc, zlib.crc32(HAND_PAYLOAD) & 0xFFFFFFFF)
        self.assertEqual(frame.end, len(data))
        self.assertEqual(log.good_bytes, len(data))
        self.assertIsNone(log.tail)

    def test_ms_zigzag_hand_vectors(self):
        # 0x0a -> +5, 0x03 -> -2
        points = (
            Point(0.0, 0.0, 0.0, 0.0, 0),
            Point(0.0, 0.0, 0.0, 0.0, 5),
            Point(0.0, 0.0, 0.0, 0.0, 3),
        )
        edit = Edit("e", 0, (Stroke("s", USER, FRONT, "", True, 0, PEN, 0, 0.0, "", points),), (), None)
        payload = wire.encode_edit(edit)
        expected_points = (
            b"\x03"
            + b"\x00\x00\x00\x00\x00"
            + b"\x00\x00\x00\x00\x0a"
            + b"\x00\x00\x00\x00\x03"
        )
        self.assertTrue(payload.endswith(expected_points + b"\x00\x00"))
        self.assertEqual(wire.decode_edit(payload), edit)

    def test_ms_zigzag_wraps_across_the_signed_boundary(self):
        points = (
            Point(0.0, 0.0, 0.0, 0.0, 0),
            Point(0.0, 0.0, 0.0, 0.0, 2147483647),
            Point(0.0, 0.0, 0.0, 0.0, -2147483648),
        )
        edit = Edit("e", 0, (Stroke("s", USER, FRONT, "", True, 0, PEN, 0, 0.0, "", points),), (), None)
        payload = wire.encode_edit(edit)
        # delta +2147483647 -> zigzag 0xfffffffe -> fe ff ff ff 0f; delta +1 -> 02
        expected_points = (
            b"\x03"
            + b"\x00\x00\x00\x00\x00"
            + b"\x00\x00\x00\x00" + bytes.fromhex("feffffff0f")
            + b"\x00\x00\x00\x00\x02"
        )
        self.assertTrue(payload.endswith(expected_points + b"\x00\x00"))
        self.assertEqual(wire.decode_edit(payload).put[0].points, points)


class KotlinGoldenTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.raw = bytes.fromhex(KOTLIN_GOLDEN_HEX)
        cls.log = wire.parse(cls.raw)

    def test_golden_shape(self):
        self.assertEqual(len(self.raw), 162)
        self.assertEqual(self.log.status, "ok")
        self.assertEqual(self.log.sha256, hashlib.sha256(self.raw).hexdigest())
        self.assertEqual(len(self.log.frames), 2)
        self.assertEqual([f.offset for f in self.log.frames], [8, 83])
        self.assertEqual(self.log.frames[0].length, 0x3F)
        self.assertEqual(self.log.frames[1].end, 162)

    def test_golden_first_frame_is_default_brush_stroke(self):
        first = self.log.frames[0].edit
        self.assertEqual(first.action, "edit")
        self.assertEqual(first.time, 1797930000000)
        self.assertEqual(len(first.put), 1)
        stroke = first.put[0]
        self.assertIsInstance(stroke, Stroke)
        self.assertEqual(stroke.id, "s0001")
        self.assertEqual(stroke.points, (Point(12.5, 20.25, 0.5, 0.0, 0),))
        self.assertEqual(stroke.started, 1797930000000)
        self.assertEqual((stroke.author, stroke.side, stroke.qa, stroke.kept, stroke.line), (USER, FRONT, "", True, ""))
        self.assertEqual(stroke.tool, PEN)
        self.assertEqual(stroke.color, -0x00DCDCDD)
        self.assertEqual(struct.pack("<f", stroke.width), struct.pack("<f", 1.6))

    def test_golden_second_frame_is_text_object_with_qa(self):
        second = self.log.frames[1].edit
        self.assertEqual(second.action, "ask")
        self.assertEqual(second.time, 1797930000100)
        item = second.put[0]
        self.assertIsInstance(item, Obj)
        self.assertEqual((item.id, item.kind, item.body), ("o0001", "text", "x"))
        self.assertEqual((item.left, item.top, item.right, item.bottom), (10.0, 20.0, 30.0, 40.0))
        self.assertEqual((item.author, item.side, item.qa, item.kept), (USER, FRONT, "", True))
        self.assertIsNone(item.seam)
        self.assertFalse(item.folded)
        self.assertEqual(item.source, "")
        self.assertEqual(second.answer, QA("a0001", "s0001", "[]"))

    def test_golden_reencodes_byte_identically(self):
        for frame in self.log.frames:
            self.assertEqual(wire.encode_edit(frame.edit), frame.payload)

    def test_golden_torn_tail_keeps_the_complete_prefix(self):
        torn = self.raw[: 83 + 10]
        log = wire.parse(torn)
        self.assertEqual(log.status, "tail")
        self.assertEqual(log.good_bytes, 83)
        self.assertEqual(log.tail.bytes, 10)
        self.assertEqual(log.tail.offset, 83)
        self.assertEqual(len(log.frames), 1)
        self.assertEqual(wire.build_log([f.edit for f in log.frames]), self.raw[:83])


class ContainerNegativeTests(unittest.TestCase):
    def test_empty_file_is_an_empty_page(self):
        log = wire.parse(b"")
        self.assertEqual((log.status, log.size, log.good_bytes, log.frames, log.tail), ("empty", 0, 0, (), None))

    def test_strict_signature_prefix_is_a_tail(self):
        for length in range(1, 8):
            log = wire.parse(wire.MAGIC[:length])
            self.assertEqual(log.status, "signature_prefix")
            self.assertEqual(log.good_bytes, 0)
            self.assertEqual(log.tail.bytes, length)

    def test_signature_only_is_a_valid_empty_log(self):
        log = wire.parse(wire.MAGIC)
        self.assertEqual((log.status, log.good_bytes, log.frames), ("ok", 8, ()))

    def test_unknown_signature_is_a_format_error(self):
        with self.assertRaises(FormatError):
            wire.parse(b"SGPX\r\n\x1a\n" + b"\x00" * 8)
        with self.assertRaises(FormatError):
            wire.parse(b"SGPX")
        # a strict prefix of the signature is a truncated first write, not an error
        self.assertEqual(wire.parse(b"SGP1").status, "signature_prefix")

    def test_short_frame_header_is_a_tail(self):
        log = wire.parse(wire.MAGIC + b"\x01\x02\x03")
        self.assertEqual(log.status, "tail")
        self.assertEqual(log.tail.reason, "short frame header")
        self.assertEqual(log.tail.bytes, 3)

    def test_declared_data_beyond_eof_is_a_tail(self):
        data = wire.build_log([HAND_EDIT])
        log = wire.parse(data[:-3])
        self.assertEqual(log.status, "tail")
        self.assertEqual(log.tail.reason, "declared frame data exceeds file size")
        self.assertEqual(log.frames, ())

    def test_final_frame_crc_mismatch_is_a_tail(self):
        data = bytearray(wire.build_log([HAND_EDIT]))
        data[-1] ^= 0xFF
        log = wire.parse(bytes(data))
        self.assertEqual(log.status, "tail")
        self.assertEqual(log.tail.reason, "final frame CRC mismatch")
        self.assertEqual(log.frames, ())

    def test_non_final_crc_mismatch_is_a_format_error(self):
        data = bytearray(bytes.fromhex(KOTLIN_GOLDEN_HEX))
        data[8 + 8 + 3] ^= 0xFF  # inside frame 0's payload
        with self.assertRaises(FormatError):
            wire.parse(bytes(data))

    def test_length_complement_mismatch_is_a_format_error(self):
        data = bytearray(bytes.fromhex(KOTLIN_GOLDEN_HEX))
        data[8 + 4] ^= 0xFF
        with self.assertRaises(FormatError):
            wire.parse(bytes(data))

    def test_zero_length_frame_is_a_format_error(self):
        header = struct.pack("<II", 0, 0 ^ 0xFFFFFFFF)
        with self.assertRaises(FormatError):
            wire.parse(wire.MAGIC + header + struct.pack("<I", zlib.crc32(b"")))

    def test_oversized_frame_length_is_a_format_error(self):
        header = struct.pack("<II", 0x7FFFFFFF, 0x7FFFFFFF ^ 0xFFFFFFFF)
        with self.assertRaises(FormatError):
            wire.parse(wire.MAGIC + header + b"\x00" * 4)


class PayloadNegativeTests(unittest.TestCase):
    def _framed(self, payload: bytes) -> bytes:
        return wire.MAGIC + wire.encode_frame(payload)

    def _patched(self, offset: int, value: int) -> bytes:
        data = bytearray(HAND_PAYLOAD)
        data[offset] = value
        return bytes(data)

    def test_trailing_payload_byte_is_rejected(self):
        with self.assertRaises(FormatError):
            wire.parse(self._framed(HAND_PAYLOAD + b"\x00"))

    def test_non_minimal_varuint_is_rejected(self):
        payload = b"\x81\x00a" + HAND_PAYLOAD[2:]
        with self.assertRaises(FormatError):
            wire.decode_edit(payload)

    def test_varuint_overflow_is_rejected(self):
        payload = b"\x80\x80\x80\x80\x10" + HAND_PAYLOAD[2:]
        with self.assertRaises(FormatError):
            wire.decode_edit(payload)

    def test_bool_byte_two_is_rejected(self):
        payload = b"\x01a" + b"\x00" * 8 + b"\x00" + b"\x00" + b"\x02"
        with self.assertRaises(FormatError):
            wire.decode_edit(payload)

    def test_invalid_utf8_is_rejected(self):
        payload = b"\x01\xff" + HAND_PAYLOAD[2:]
        with self.assertRaises(FormatError):
            wire.decode_edit(payload)

    def test_unknown_item_tag_is_rejected(self):
        tag_offset = len(ACTION + TIME + PUT_COUNT)
        with self.assertRaises(FormatError):
            wire.decode_edit(self._patched(tag_offset, 4))

    def test_unknown_author_is_rejected(self):
        author_offset = len(ACTION + TIME + PUT_COUNT + TAG + ITEM_ID)
        with self.assertRaises(FormatError):
            wire.decode_edit(self._patched(author_offset, 2))

    def test_unknown_side_is_rejected(self):
        author_offset = len(ACTION + TIME + PUT_COUNT + TAG + ITEM_ID)
        with self.assertRaises(FormatError):
            wire.decode_edit(self._patched(author_offset + 1, 2))

    def test_unknown_tool_is_rejected(self):
        tool_offset = len(ACTION + TIME + PUT_COUNT + TAG + ITEM_ID + ENUMS + QA_FIELD + KEPT + STARTED)
        with self.assertRaises(FormatError):
            wire.decode_edit(self._patched(tool_offset, 6))

    def test_bad_kept_bool_is_rejected(self):
        kept_offset = len(ACTION + TIME + PUT_COUNT + TAG + ITEM_ID + ENUMS + QA_FIELD)
        with self.assertRaises(FormatError):
            wire.decode_edit(self._patched(kept_offset, 2))

    def test_empty_point_vector_is_rejected(self):
        point_count_offset = len(ACTION + TIME + PUT_COUNT + TAG + ITEM_ID + ENUMS + QA_FIELD + KEPT + STARTED + TOOL + COLOR + WIDTH + LINE)
        payload = bytearray(HAND_PAYLOAD)
        payload[point_count_offset] = 0
        with self.assertRaises(FormatError):
            wire.decode_edit(bytes(payload))

    def test_vector_count_beyond_payload_is_rejected(self):
        payload = ACTION + TIME + b"\x05"
        with self.assertRaises(FormatError):
            wire.decode_edit(payload)

    def test_string_length_beyond_payload_is_rejected(self):
        with self.assertRaises(FormatError):
            wire.decode_edit(b"\x09a")


if __name__ == "__main__":
    unittest.main()
