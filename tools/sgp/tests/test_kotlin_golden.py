import json
import struct
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from sgp.export import export_local, export_public, verify_report  # noqa: E402
from sgp.format import build_sgp_bytes, read_sgp_bytes  # noqa: E402
from sgp.scene import (  # noqa: E402
    PAGE_H,
    PAGE_W,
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
    edit_from_json,
    edit_to_json,
    page_from_json,
    replay,
)

# Captured from the real Kotlin store on 2026-12-22 (PageLog.append):
#   frame 1: Edit(put=[Stroke("s0001", [Pt(12.5f, 20.25f)], Brush(),
#                started=1797930000000, author=USER, side=FRONT, qa="", kept=true, line="")],
#                action="edit", time=1797930000000)
#   frame 2: Edit(put=[Obj("o0001", "text", Box(10f, 20f, 30f, 40f), "x")],
#                answer=QA("a0001", "s0001", "[]"), action="ask", time=1797930000100)
# The stroke uses the default Brush() (PEN, 0xff232323, 1.6f) and default fields.
KOTLIN_DEFAULT_GOLDEN_HEX = (
    "534750310d0a1a0a3f000000c0ffffff0465646974809efa9ca20100000101057330303031000000"
    "01809efa9ca201000000232323ffcdcccc3f00018080a08a048080888d04808080f803000000008e"
    "2e9f3c43000000bcffffff0361736be49efa9ca20100000102056f30303031000000010474657874"
    "000020410000a0410000f0410000204201780000000001056130303031057330303031025b5d2609"
    "6834"
)


# PageLog.append(Edit(listOf(Stroke("S3", [Pt(42f, 912f), Pt(100f, 972f, ms=38)],
#     line="L9", seam=750.25f, folded=true)), action="fold", time=2L))
KOTLIN_STRIP_GOLDEN_HEX = (
    "534750310d0a1a0a4d000000b2ffffff04666f6c640200000000000000010302533300000001"
    "000000000000000000232323ffcdcccc3f024c3900903b4401028080a09104808090a3048080"
    "80f80300008080800780805c00004c00008b0cb229"
)


class KotlinGoldenTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.raw = bytes.fromhex(KOTLIN_DEFAULT_GOLDEN_HEX)
        cls.result = read_sgp_bytes(cls.raw)
        cls.page = replay(cls.result.edits)

    def test_kotlin_strip_frame_preserves_base_prefix_and_roundtrips_json(self):
        strip = bytes.fromhex(KOTLIN_STRIP_GOLDEN_HEX)
        self.assertEqual(len(strip), 97)
        mixed = self.raw + strip[8:]
        result = read_sgp_bytes(mixed)
        expected = Stroke("S3", (Pt(42, 912), Pt(100, 972, ms=38)), line="L9", seam=750.25, folded=True)
        self.assertEqual(result.edits, self.result.edits + (Edit((expected,), action="fold", time=2),))
        self.assertEqual(build_sgp_bytes(result.edits), mixed)
        page = replay(result.edits)
        doc = export_public(page)
        self.assertNotIn("seam", doc["items"][0])
        self.assertEqual(doc["items"][-1]["seam"], 750.25)
        self.assertTrue(doc["items"][-1]["folded"])
        local = export_local(result.edits, page)
        self.assertEqual(page_from_json(local["page"]), page)
        self.assertEqual(build_sgp_bytes([edit_from_json(e) for e in local["edits"]]), mixed)

    def test_golden_length_and_header(self):
        self.assertEqual(len(self.raw), 162)
        self.assertTrue(self.raw.startswith(b"SGP1\r\n\x1a\n"))

    def test_decodes_kotlin_written_default_brush_stroke_and_object(self):
        result = self.result
        self.assertEqual(result.status, "ok")
        self.assertEqual(result.good_bytes, len(self.raw))
        self.assertEqual(result.tail_bytes, 0)
        self.assertEqual(len(result.edits), 2)

        first, second = result.edits
        self.assertEqual(
            first,
            Edit(
                put=(
                    Stroke(
                        "s0001",
                        (Pt(12.5, 20.25, 0.5, 0.0, 0),),
                        Brush(),
                        started=1797930000000,
                        author=Author.USER,
                        side=Side.FRONT,
                        qa="",
                        kept=True,
                        line="",
                    ),
                ),
                action="edit",
                time=1797930000000,
            ),
        )
        stroke = first.put[0]
        self.assertEqual(stroke.brush.tool, Tool.PEN)
        self.assertEqual(stroke.brush.color, -0x00DCDCDD)  # 0xff232323 as signed Int
        self.assertEqual(stroke.brush.width, Brush().width)
        self.assertEqual(struct.pack("<f", stroke.brush.width), struct.pack("<f", 1.6))

        self.assertEqual(
            second,
            Edit(
                put=(
                    Obj(
                        "o0001",
                        "text",
                        Box(10.0, 20.0, 30.0, 40.0),
                        "x",
                        author=Author.USER,
                        side=Side.FRONT,
                        qa="",
                        kept=True,
                        seam=None,
                        folded=False,
                        source="",
                    ),
                ),
                answer=QA("a0001", "s0001", "[]"),
                action="ask",
                time=1797930000100,
            ),
        )

    def test_reencode_is_byte_identical_to_kotlin_file(self):
        self.assertEqual(build_sgp_bytes(self.result.edits), self.raw)

    def test_public_export_of_kotlin_default_brush(self):
        doc = export_public(self.page)
        self.assertEqual(doc["format"], "sgp-export/1")
        self.assertEqual(doc["scope"], "export")
        self.assertEqual(doc["width"], PAGE_W)
        self.assertEqual(doc["height"], PAGE_H)
        self.assertEqual(len(doc["items"]), 2)
        stroke_doc, obj_doc = doc["items"]
        self.assertEqual(
            stroke_doc,
            {
                "type": "stroke",
                "id": "s0001",
                "box": {"left": 11.7, "top": 19.45, "right": 13.3, "bottom": 21.05},
                "author": "USER",
                "side": "FRONT",
                "qa": "",
                "kept": True,
                "points": [{"x": 12.5, "y": 20.25, "pressure": 0.5, "tilt": 0.0, "ms": 0}],
                "brush": {"tool": "PEN", "color": "#ff232323", "width": 1.6},
                "started": 1797930000000,
                "line": "",
            },
        )
        self.assertEqual(
            obj_doc,
            {
                "type": "obj",
                "id": "o0001",
                "kind": "text",
                "box": {"left": 10.0, "top": 20.0, "right": 30.0, "bottom": 40.0},
                "body": "x",
                "author": "USER",
                "side": "FRONT",
                "qa": "",
                "kept": True,
                "seam": None,
                "folded": False,
                "source": "",
            },
        )
        json.dumps(doc, ensure_ascii=False, allow_nan=False)

    def test_local_export_roundtrips_the_kotlin_file(self):
        local = export_local(self.result.edits, self.page)
        self.assertEqual(len(local["edits"]), 2)
        self.assertEqual(page_from_json(local["page"]), self.page)
        self.assertEqual(tuple(edit_from_json(e) for e in local["edits"]), self.result.edits)

    def test_verify_report_on_kotlin_file(self):
        report = verify_report(file_name="kotlin_default.sgp", data=self.raw, result=self.result)
        self.assertTrue(report["ok"])
        self.assertEqual(report["status"], "ok")
        self.assertEqual(report["frames"], 2)
        self.assertEqual(report["bytes"], 162)
        self.assertEqual(report["tail_bytes"], 0)
        self.assertEqual(report["scene"]["strokes"], 1)
        self.assertEqual(report["scene"]["objects"], 1)
        self.assertEqual(report["scene"]["points"], 1)
        self.assertEqual(report["scene"]["answers"], 1)
        self.assertEqual(report["scene"]["exportable"], 2)

    def test_kotlin_file_torn_tail_matches_python_reencode_prefix(self):
        first_frame_end = 8 + 8 + 0x3F + 4  # magic + header + payload + CRC
        self.assertEqual(first_frame_end, 83)
        torn = self.raw[: first_frame_end + 10]
        result = read_sgp_bytes(torn)
        self.assertEqual(result.status, "tail")
        self.assertEqual(result.good_bytes, first_frame_end)
        self.assertEqual(result.tail_bytes, 10)
        self.assertEqual(len(result.edits), 1)
        self.assertEqual(build_sgp_bytes(result.edits), self.raw[:first_frame_end])


if __name__ == "__main__":
    unittest.main()
