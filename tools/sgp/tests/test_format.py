import struct
import sys
import unittest
import zlib
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from sgp.format import (  # noqa: E402
    MAGIC,
    MAX_PAYLOAD,
    SNAPSHOT_MAGIC,
    SgpFormatError,
    _Reader,
    build_sgp_bytes,
    decode_edit,
    encode_edit,
    encode_varuint,
    frame_bytes,
    read_sgp_bytes,
)
from sgp.scene import (  # noqa: E402
    Author,
    Box,
    Brush,
    Edit,
    Obj,
    Pt,
    QA,
    Side,
    Stroke,
    Tool,
    argb,
)
from sgp.synth import build_preset  # noqa: E402


def small_stroke(i=1, ms=(0, 12)):
    points = tuple(Pt(10.5 + k, 20.25 + k, 0.5 + 0.1 * k, 0.1 * k, m) for k, m in enumerate(ms))
    return Stroke(
        f"s{i:04d}",
        points,
        Brush(Tool.PEN, argb(0xFF232323), 1.2),
        started=1_700_000_000_000 + i,
        author=Author.USER,
        side=Side.FRONT,
        qa="",
        kept=True,
        line="l0001",
    )


def small_edit(i=1):
    return Edit(put=(small_stroke(i),), action="edit", time=1_700_000_000_000 + i * 1000)


def frame(payload: bytes) -> bytes:
    return frame_bytes(payload)


class VaruintTests(unittest.TestCase):
    def test_known_encodings(self):
        cases = {0: b"\x00", 1: b"\x01", 127: b"\x7f", 128: b"\x80\x01", 300: b"\xac\x02",
                 16383: b"\xff\x7f", 16384: b"\x80\x80\x01", 0xFFFFFFFF: b"\xff\xff\xff\xff\x0f"}
        for value, expected in cases.items():
            self.assertEqual(encode_varuint(value), expected, hex(value))
            self.assertEqual(_Reader(expected).varuint(), value)
        for bad in (-1, 0x100000000, True, "1"):
            with self.assertRaises((ValueError, TypeError)):
                encode_varuint(bad)

    def test_strict_decoder_rejects_bad_varuints(self):
        bad_inputs = [
            b"",            # empty
            b"\x80",        # truncated continuation
            b"\x80\x00",    # non-minimal (two bytes encoding zero)
            b"\x81\x00",    # non-minimal
            b"\xff\xff\xff\xff\x10",  # 33 bits
            b"\x80\x80\x80\x80\x80\x00",  # too long
        ]
        for raw in bad_inputs:
            with self.assertRaises(SgpFormatError, msg=raw.hex()):
                _Reader(raw).varuint()


class FrameTests(unittest.TestCase):
    def test_magic_bytes_match_format_md(self):
        self.assertEqual(MAGIC, bytes([0x53, 0x47, 0x50, 0x31, 0x0D, 0x0A, 0x1A, 0x0A]))
        self.assertEqual(SNAPSHOT_MAGIC, bytes([0x53, 0x47, 0x53, 0x31, 0x0D, 0x0A, 0x1A, 0x0A]))

    def test_frame_layout_length_xor_payload_crc(self):
        edit = small_edit(1)
        payload = encode_edit(edit)
        data = build_sgp_bytes([edit])
        self.assertTrue(data.startswith(MAGIC))
        self.assertEqual(len(data), 8 + 8 + len(payload) + 4)
        n, n_check = struct.unpack_from("<II", data, 8)
        self.assertEqual(n, len(payload))
        self.assertEqual(n_check, n ^ 0xFFFFFFFF)
        self.assertEqual(data[16:16 + n], payload)
        crc = struct.unpack_from("<I", data, 16 + n)[0]
        self.assertEqual(crc, zlib.crc32(payload) & 0xFFFFFFFF)
        # payload field order: action string, time i64, ...
        self.assertEqual(payload[:5], b"\x04edit")
        self.assertEqual(struct.unpack_from("<q", payload, 5)[0], edit.time)
        self.assertEqual(decode_edit(payload), edit)

    def test_frame_bytes_bounds(self):
        with self.assertRaises(ValueError):
            frame_bytes(b"")
        self.assertEqual(frame_bytes(b"x")[0:8], struct.pack("<II", 1, 1 ^ 0xFFFFFFFF))

    def test_point_delta_roundtrip_with_negative_and_wrapped_ms(self):
        points = (
            Pt(1.5, 2.5, 0.3, -0.2, 0),
            Pt(1.75, 2.0, 0.31, -0.25, 5),
            Pt(0.0, 100.25, 0.9, 0.9, -3),
            Pt(595.0, 842.0, 1.0, 1.0, 2**31 - 1),
            Pt(10.0, 10.0, 0.5, 0.0, -(2**31)),
            Pt(10.0, 10.0, 0.5, 0.0, 0),
        )
        stroke = Stroke("s-ms", points, Brush(Tool.PEN, 0, 1.6), started=-5, kept=True)
        edit = Edit(put=(stroke,), action="weird", time=-(2**40))
        decoded = decode_edit(encode_edit(edit))
        self.assertEqual(decoded, edit)
        self.assertEqual([p.ms for p in decoded.put[0].points], [p.ms for p in points])

    def test_first_point_encodes_raw_bit_patterns_and_zero_delta_ms(self):
        stroke = Stroke("s1", (Pt(12.5, 20.5, 0.5, 0.25, 0),), Brush(Tool.PEN, 0xFF232323, 1.2))
        payload = encode_edit(Edit(put=(stroke,)))
        # Locate point vector by decoding prefix length manually via a private reader.
        r = _Reader(payload)
        self.assertEqual(r.string(), "edit")
        r.i64()
        self.assertEqual(r.varuint(), 1)
        self.assertEqual(r.u8(), 1)  # stroke tag
        self.assertEqual(r.string(), "s1")
        self.assertEqual(r.u8(), 0)  # USER
        self.assertEqual(r.u8(), 0)  # FRONT
        self.assertEqual(r.string(), "")
        self.assertTrue(r.bool())
        r.i64()
        self.assertEqual(r.u8(), 0)  # PEN
        r.i32()
        r.f32()
        self.assertEqual(r.string(), "")
        self.assertEqual(r.varuint(), 1)  # one point
        fx = struct.unpack("<I", struct.pack("<f", 12.5))[0]
        fy = struct.unpack("<I", struct.pack("<f", 20.5))[0]
        fp = struct.unpack("<I", struct.pack("<f", 0.5))[0]
        ft = struct.unpack("<I", struct.pack("<f", 0.25))[0]
        self.assertEqual(r.varuint(), fx)  # previous bits are zero initially
        self.assertEqual(r.varuint(), fy)
        self.assertEqual(r.varuint(), fp)
        self.assertEqual(r.varuint(), ft)
        self.assertEqual(r.varuint(), 0)  # ms delta 0 -> zigzag 0
        self.assertEqual(r.remaining(), 2)  # remove vector count + answer optional bool
        self.assertEqual(r.varuint(), 0)  # remove is empty
        self.assertFalse(r.bool())  # no answer
        self.assertEqual(r.remaining(), 0)

    def test_strip_anchor_and_fold_flag_are_validated_inside_complete_frames(self):
        stroke = Stroke("strip", (Pt(10, 910),), seam=750.25)
        payload = encode_edit(Edit(put=(stroke,)))
        field = struct.pack("<fB", 750.25, 0)
        self.assertEqual(payload.count(field), 1)
        self.assertEqual(decode_edit(payload).put, (stroke,))
        for bad in (0.0, -1.0, 842.0, float("inf"), float("nan")):
            with self.subTest(anchor=bad), self.assertRaisesRegex(SgpFormatError, "strip anchor"):
                read_sgp_bytes(MAGIC + frame(payload.replace(field, struct.pack("<fB", bad, 0))))
        with self.assertRaisesRegex(SgpFormatError, "invalid bool"):
            read_sgp_bytes(MAGIC + frame(payload.replace(field, struct.pack("<fB", 750.25, 2))))
        with self.assertRaises(ValueError):
            Stroke("invalid", (Pt(10, 20),), folded=True)

    def test_roundtrip_all_synthetic_presets(self):
        for name in ("derivation", "draft", "notes", "dense"):
            edits = tuple(build_preset(name, 20261222))
            data = build_sgp_bytes(edits)
            result = read_sgp_bytes(data)
            self.assertEqual(result.status, "ok", name)
            self.assertEqual(result.edits, edits, name)
            self.assertEqual(result.file_bytes, len(data))
            self.assertEqual(result.good_bytes, len(data))
            self.assertEqual(result.tail_bytes, 0)


class ReadTests(unittest.TestCase):
    def test_empty_file_is_empty_page(self):
        result = read_sgp_bytes(b"")
        self.assertEqual(result.status, "empty")
        self.assertEqual(result.edits, ())
        self.assertEqual(result.file_bytes, 0)
        self.assertEqual(result.good_bytes, 0)
        self.assertEqual(result.tail_bytes, 0)

    def test_strict_signature_prefix_recovers_as_empty(self):
        for k in range(1, 8):
            result = read_sgp_bytes(MAGIC[:k])
            self.assertEqual(result.status, "signature_prefix", k)
            self.assertEqual(result.edits, ())
            self.assertEqual(result.good_bytes, 0)
            self.assertEqual(result.tail_bytes, k)
            self.assertEqual(result.file_bytes, k)

    def test_magic_only_is_ok_empty_page(self):
        result = read_sgp_bytes(MAGIC)
        self.assertEqual(result.status, "ok")
        self.assertEqual(result.edits, ())
        self.assertEqual(result.good_bytes, 8)

    def test_unknown_signature_errors(self):
        for data in (b"X", b"the quick brown fox", b"SGP2\r\n\x1a\n", b"SGP1\r\n\x1aX",
                     b"XGP1\r\n\x1a\n", b"\x00"):
            with self.assertRaises(SgpFormatError, msg=repr(data)):
                read_sgp_bytes(data)

    def test_truncation_sweep_always_reads_a_consistent_prefix(self):
        edits = tuple(small_edit(i) for i in range(1, 5))
        full = build_sgp_bytes(edits)
        self.assertLess(len(full), 4000)
        frame_offsets = [8]
        pos = 8
        for edit in edits:
            payload = encode_edit(edit)
            pos += 8 + len(payload) + 4
            frame_offsets.append(pos)
        for cut in range(0, len(full) + 1):
            data = full[:cut]
            result = read_sgp_bytes(data)
            if cut == 0:
                self.assertEqual(result.status, "empty")
                continue
            if cut < 8:
                self.assertEqual(result.status, "signature_prefix")
                self.assertEqual(result.edits, ())
                continue
            good = result.good_bytes
            self.assertEqual(full[:good], build_sgp_bytes(result.edits))
            self.assertEqual(result.tail_bytes, cut - good)
            self.assertEqual(result.file_bytes, cut)
            count = sum(1 for off in frame_offsets[1:] if off <= good)
            self.assertEqual(result.edits, edits[:count])
            if cut in frame_offsets:
                self.assertEqual(result.status, "ok")
                self.assertEqual(result.tail_bytes, 0)
                self.assertEqual(good, cut)
            else:
                self.assertEqual(result.status, "tail")
                self.assertGreater(result.tail_bytes, 0)

    def test_truncated_tail_reasons(self):
        base = build_sgp_bytes([small_edit(1)])
        # short frame header
        result = read_sgp_bytes(base + b"\x01\x02\x03")
        self.assertEqual(result.status, "tail")
        self.assertEqual(result.edits, (small_edit(1),))
        self.assertEqual(result.good_bytes, len(base))
        self.assertEqual(result.tail_bytes, 3)
        self.assertEqual(result.tail_reason, "short frame header")
        # declared frame data exceeds file size (payload + CRC missing)
        header = struct.pack("<II", 100, 100 ^ 0xFFFFFFFF) + b"abcde"
        result = read_sgp_bytes(base + header)
        self.assertEqual(result.status, "tail")
        self.assertEqual(result.good_bytes, len(base))
        self.assertEqual(result.tail_bytes, len(header))
        self.assertEqual(result.tail_reason, "declared frame data exceeds file size")
        # final frame CRC mismatch truncates to frame start
        broken = bytearray(base)
        broken[-1] ^= 0xFF
        result = read_sgp_bytes(bytes(broken))
        self.assertEqual(result.status, "tail")
        self.assertEqual(result.edits, ())
        self.assertEqual(result.good_bytes, 8)
        self.assertEqual(result.tail_bytes, len(base) - 8)
        self.assertEqual(result.tail_reason, "final frame CRC mismatch")

    def test_final_frame_with_crc_mismatch_after_valid_frames(self):
        first = small_edit(1)
        second = small_edit(2)
        data = bytearray(build_sgp_bytes([first, second]))
        data[-1] ^= 0x01  # corrupt CRC of the final frame
        result = read_sgp_bytes(bytes(data))
        self.assertEqual(result.status, "tail")
        self.assertEqual(result.edits, (first,))
        self.assertEqual(result.good_bytes, 8 + 8 + len(encode_edit(first)) + 4)
        self.assertEqual(result.tail_reason, "final frame CRC mismatch")

    def test_non_final_crc_mismatch_is_an_error(self):
        first = small_edit(1)
        second = small_edit(2)
        data = bytearray(build_sgp_bytes([first, second]))
        # flip a payload byte in the first frame
        data[8 + 8 + 2] ^= 0x01
        with self.assertRaises(SgpFormatError):
            read_sgp_bytes(bytes(data))

    def test_complete_header_length_check_failure_is_an_error(self):
        base = build_sgp_bytes([small_edit(1)])
        bad = base + struct.pack("<II", 5, 0) + b"abcdefgh"
        with self.assertRaises(SgpFormatError):
            read_sgp_bytes(bad)
        bad2 = base + struct.pack("<II", 0, 0xFFFFFFFF) + b"\x00\x00\x00\x00"
        with self.assertRaises(SgpFormatError):
            read_sgp_bytes(bad2)
        bad3 = base + struct.pack("<II", MAX_PAYLOAD + 1, (MAX_PAYLOAD + 1) ^ 0xFFFFFFFF)
        with self.assertRaises(SgpFormatError):
            read_sgp_bytes(bad3)

    def test_valid_crc_but_undecodable_payload_is_an_error_even_at_eof(self):
        # Empty action string, then nothing else: decode fails after CRC passes.
        payload = b"\x00"
        data = MAGIC + frame(payload)
        with self.assertRaises(SgpFormatError):
            read_sgp_bytes(data)
        # Valid frame prefix followed by a CRC-valid but undecodable final frame.
        good = frame(encode_edit(small_edit(1)))
        with self.assertRaises(SgpFormatError):
            read_sgp_bytes(MAGIC + good + frame(payload))
        # Trailing bytes inside a CRC-valid payload are rejected.
        payload2 = encode_edit(small_edit(1)) + b"\x00"
        with self.assertRaises(SgpFormatError):
            read_sgp_bytes(MAGIC + frame(payload2))

    def test_invalid_enum_and_empty_point_vector_rejected(self):
        # Hand-build a stroke item with zero points but otherwise valid encoding.
        def varuint(v):
            return encode_varuint(v)

        def string(s):
            raw = s.encode("utf-8")
            return varuint(len(raw)) + raw

        payload = (
            string("edit") + struct.pack("<q", 0) + varuint(1)
            + b"\x01" + string("s1") + b"\x00\x00" + string("") + b"\x01"
            + struct.pack("<q", 0) + b"\x00" + struct.pack("<i", 0)
            + struct.pack("<f", 1.2) + string("") + varuint(0)
            + varuint(0)  # remove vector
            + b"\x00"  # answer optional = false
        )
        with self.assertRaises(SgpFormatError):
            read_sgp_bytes(MAGIC + frame(payload))

        good_item = encode_edit(small_edit(1))
        # unknown author code 2 in the item
        payload_bad_author = bytearray(good_item)
        # find position: after action string(5) + time(8) + put count(1) + tag(1) + id len(1)+id(5)
        idx = 5 + 8 + 1 + 1 + 1 + 5
        self.assertEqual(payload_bad_author[idx], 0)  # author USER
        payload_bad_author[idx] = 2
        with self.assertRaises(SgpFormatError):
            read_sgp_bytes(MAGIC + frame(bytes(payload_bad_author)))

    def test_eof_after_complete_frames_then_short_header(self):
        edits = (small_edit(1), small_edit(2))
        base = build_sgp_bytes(edits)
        result = read_sgp_bytes(base + b"\x00" * 7)
        self.assertEqual(result.status, "tail")
        self.assertEqual(result.edits, edits)
        self.assertEqual(result.tail_bytes, 7)


if __name__ == "__main__":
    unittest.main()
