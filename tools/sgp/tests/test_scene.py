import json
import math
import struct
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from sgp import scene  # noqa: E402
from sgp.scene import (  # noqa: E402
    PAGE_H,
    PAGE_W,
    Author,
    Box,
    Brush,
    Edit,
    Obj,
    Page,
    Paper,
    Pt,
    QA,
    Side,
    Stroke,
    Tool,
    argb,
    box_from_json,
    box_to_json,
    brush_from_json,
    brush_to_json,
    color_from_json,
    color_hex,
    edit_from_json,
    edit_to_json,
    f32,
    f32_json,
    item_from_json,
    item_to_json,
    obj_to_json,
    page_from_json,
    page_to_json,
    pt_from_json,
    pt_to_json,
    qa_from_json,
    qa_to_json,
    replay,
    stroke_to_json,
)


class SceneTests(unittest.TestCase):
    def test_constants_and_defaults_match_scene_kt(self):
        self.assertEqual(PAGE_W, 595.0)
        self.assertEqual(PAGE_H, 842.0)
        self.assertEqual(argb(0xFF232323), scene.DEFAULT_COLOR)
        brush = Brush()
        self.assertEqual(brush.tool, Tool.PEN)
        self.assertEqual(brush.color, argb(0xFF232323))
        self.assertEqual(brush.width, f32(1.6))
        pt = Pt(1.1, 2.2)
        self.assertEqual(pt.pressure, 0.5)
        self.assertEqual(pt.tilt, 0.0)
        self.assertEqual(pt.ms, 0)
        self.assertEqual(pt.x, f32(1.1))
        self.assertEqual([t.value for t in Tool], [0, 1, 2, 3, 4, 5])
        self.assertEqual([a.value for a in Author], [0, 1])
        self.assertEqual([s.value for s in Side], [0, 1])
        self.assertEqual(
            [p.value for p in Paper], ["DOTS", "LINES", "GRID", "PLAIN"]
        )

    def test_box_geometry(self):
        box = Box(10, 20, 30, 40)
        self.assertEqual(box.width, 20.0)
        self.assertEqual(box.height, 20.0)
        self.assertEqual(box.cx, 20.0)
        self.assertEqual(box.cy, 30.0)
        self.assertTrue(box.contains(10, 40))
        self.assertFalse(box.contains(9.9, 30))
        self.assertTrue(box.intersects(Box(25, 35, 50, 60)))
        self.assertFalse(box.intersects(Box(30.1, 0, 40, 50)))
        self.assertEqual(box.translate(5, -5), Box(15, 15, 35, 35))
        self.assertEqual(box.pad(2), Box(8, 18, 32, 42))
        self.assertEqual(box.union(Box(0, 30, 15, 50)), Box(0, 20, 30, 50))

    def test_stroke_requires_points_and_pads_box(self):
        with self.assertRaises(ValueError):
            Stroke("s1", ())
        stroke = Stroke("s1", (Pt(10, 20), Pt(30, 40)), Brush(Tool.PEN, 0xFF232323, 2.0))
        self.assertEqual(stroke.box, Box(9, 19, 31, 41))
        single = Stroke("s2", (Pt(50, 60),), Brush(Tool.PEN, 0xFF232323, 2.0))
        self.assertEqual(single.box, Box(49, 59, 51, 61))
        self.assertEqual(single.box.width, 2.0)

    def test_obj_defaults_and_normalization(self):
        obj = Obj("o1", "formula", Box(1, 2, 3, 4), "x^2")
        self.assertEqual(obj.author, Author.USER)
        self.assertEqual(obj.side, Side.FRONT)
        self.assertEqual(obj.qa, "")
        self.assertTrue(obj.kept)
        self.assertIsNone(obj.seam)
        self.assertFalse(obj.folded)
        self.assertEqual(obj.source, "")
        wide = Obj("o2", "text", Box(1, 2, 3, 4), "b", seam=420.123456)
        self.assertEqual(wide.seam, f32(420.123456))

    def test_page_apply_matches_scene_kt(self):
        a = Obj("a", "text", Box(0, 0, 10, 10), "A")
        b = Obj("b", "text", Box(0, 0, 10, 10), "B")
        c = Obj("c", "text", Box(0, 0, 10, 10), "C")
        page = Page().apply(Edit(put=(a, b))).apply(Edit(put=(c,), remove=("a",)))
        self.assertEqual([i.id for i in page.items], ["b", "c"])
        # replacing an id removes the old item and appends the new one at the end
        b2 = Obj("b", "text", Box(0, 0, 10, 10), "B2")
        page = page.apply(Edit(put=(b2,)))
        self.assertEqual([i.id for i in page.items], ["c", "b"])
        self.assertEqual(page.items[-1].body, "B2")
        # put wins even when the same id is also listed in remove
        page = page.apply(Edit(put=(a,), remove=("a",)))
        self.assertEqual([i.id for i in page.items], ["c", "b", "a"])
        # removing an unknown id is a no-op
        page = page.apply(Edit(remove=("missing",)))
        self.assertEqual([i.id for i in page.items], ["c", "b", "a"])

    def test_page_answers_and_visible_exportable(self):
        qa1 = QA("a1", "s1", "[]")
        qa2 = QA("a2", "s2", "[]")
        page = Page().apply(Edit(answer=qa1)).apply(Edit(answer=None))
        self.assertEqual(page.answers, (qa1,))
        page = page.apply(Edit(answer=qa2))
        self.assertEqual(page.answers, (qa1, qa2))

        items = (
            Stroke("s1", (Pt(1, 1),), author=Author.USER, side=Side.FRONT, kept=True),
            Stroke("s2", (Pt(2, 2),), author=Author.USER, side=Side.FRONT, kept=False),
            Stroke("s3", (Pt(3, 3),), author=Author.AI, side=Side.FRONT, kept=True),
            Stroke("s4", (Pt(4, 4),), author=Author.AI, side=Side.FRONT, kept=False),
            Stroke("s5", (Pt(5, 5),), author=Author.USER, side=Side.BACK, kept=True),
        )
        page = Page(items=items)
        self.assertEqual([i.id for i in page.visible(Side.FRONT)], ["s1", "s2", "s3", "s4"])
        self.assertEqual([i.id for i in page.visible(Side.FRONT, mine=True)], ["s1", "s2"])
        self.assertEqual([i.id for i in page.visible(Side.BACK)], ["s5"])
        self.assertEqual([i.id for i in page.exportable()], ["s1", "s3"])

    def test_replay_folds_edits(self):
        edits = [
            Edit(put=(Obj("a", "text", Box(0, 0, 1, 1), "A"),)),
            Edit(put=(Obj("b", "text", Box(0, 0, 1, 1), "B"),), remove=("a",)),
            Edit(answer=QA("q1", "b", "[]")),
        ]
        page = replay(edits)
        self.assertEqual([i.id for i in page.items], ["b"])
        self.assertEqual(len(page.answers), 1)

    def test_f32_json_is_shortest_float32_decimal(self):
        self.assertEqual(f32_json(f32(1.6)), 1.6)
        self.assertEqual(json.dumps({"w": f32_json(f32(1.6))}), '{"w": 1.6}')
        for value in (0.0, 0.1, 1.6, 595.0, 842.0, 1e-5, 3.1415927, -123.456, 65504.0):
            number = f32_json(value)
            packed = struct.pack("<f", f32(value))
            self.assertEqual(struct.pack("<f", float(json.loads(json.dumps(number)))), packed)
            self.assertTrue(math.isfinite(number))
        self.assertEqual(f32_json(-0.0), 0.0)
        for bad in (float("nan"), float("inf"), float("-inf")):
            with self.assertRaises(ValueError):
                f32_json(bad)

    def test_color_helpers(self):
        self.assertEqual(color_hex(argb(0xFF232323)), "#ff232323")
        self.assertEqual(color_hex(-1), "#ffffffff")
        self.assertEqual(color_from_json("#ff232323"), argb(0xFF232323))
        self.assertEqual(color_from_json("#232323"), argb(0xFF232323))
        self.assertEqual(color_from_json("0xff232323"), argb(0xFF232323))
        self.assertEqual(color_from_json(0xFF232323), argb(0xFF232323))
        self.assertEqual(color_from_json(argb(0xFF232323)), argb(0xFF232323))
        for bad in ("#12345", "#gggggg", "xyz", True):
            with self.assertRaises(ValueError):
                color_from_json(bad)
        with self.assertRaises(ValueError):
            color_from_json(1 << 33)

    def test_point_and_box_json_roundtrip(self):
        pt = Pt(12.345, 678.9, 0.62, 0.25, 120)
        self.assertEqual(pt_from_json(pt_to_json(pt)), pt)
        self.assertEqual(pt_from_json({"x": 1, "y": 2}), Pt(1, 2))
        box = Box(1.5, 2.5, 300.25, 400.75)
        self.assertEqual(box_from_json(box_to_json(box)), box)
        brush = Brush(Tool.HIGHLIGHTER, 0x66FFC83D, 9.5)
        doc = brush_to_json(brush)
        self.assertEqual(doc["tool"], "HIGHLIGHTER")
        self.assertRegex(doc["color"], r"^#[0-9a-f]{8}$")
        self.assertEqual(brush_from_json(doc), brush)
        self.assertEqual(brush_from_json({"tool": "pen"}).tool, Tool.PEN)

    def test_stroke_and_obj_json_roundtrip(self):
        stroke = Stroke(
            "s0001",
            (Pt(10.5, 20.25, 0.5, 0.1, 0), Pt(11.5, 21.25, 0.6, 0.2, 12)),
            Brush(Tool.PEN, 0xFF1D4ED8, 1.2),
            started=1_700_000_000_123,
            author=Author.AI,
            side=Side.BACK,
            qa="a0001",
            kept=False,
            line="l0001",
        )
        doc = stroke_to_json(stroke)
        self.assertEqual(doc["type"], "stroke")
        self.assertEqual(
            set(doc),
            {"type", "id", "box", "author", "side", "qa", "kept", "points", "brush", "started", "line"},
        )
        self.assertEqual(doc["author"], "AI")
        self.assertEqual(doc["side"], "BACK")
        self.assertEqual(doc["brush"]["color"], "#ff1d4ed8")
        self.assertEqual(item_from_json(doc), stroke)
        json.dumps(doc, allow_nan=False)

        obj = Obj(
            "o0001",
            "formula",
            Box(96.5, 118.25, 430.75, 176.5),
            r"n_1 \sin\theta_1 = n_2 \sin\theta_2",
            author=Author.AI,
            side=Side.FRONT,
            qa="a0002",
            kept=True,
            seam=470.0,
            folded=True,
            source="lens.png",
        )
        odoc = obj_to_json(obj)
        self.assertEqual(odoc["type"], "obj")
        self.assertEqual(
            set(odoc),
            {"type", "id", "kind", "box", "body", "author", "side", "qa", "kept", "seam", "folded", "source"},
        )
        self.assertEqual(item_from_json(odoc), obj)
        json.dumps(odoc, allow_nan=False)

        plain = Obj("o0002", "text", Box(0, 0, 10, 10), "hello")
        pdoc = obj_to_json(plain)
        self.assertIsNone(pdoc["seam"])
        self.assertEqual(item_from_json(pdoc), plain)

    def test_edit_and_page_json_roundtrip(self):
        qa = QA("a0001", "s0001", '[{"name":"mark","arguments":{}}]')
        edit = Edit(
            put=(Obj("o1", "text", Box(0, 0, 10, 10), "正文"),),
            remove=("s9", "o9"),
            answer=qa,
            action="ask",
            time=1_700_000_000_999,
        )
        doc = edit_to_json(edit)
        self.assertEqual(set(doc), {"action", "time", "put", "remove", "answer"})
        self.assertEqual(edit_from_json(doc), edit)
        self.assertEqual(qa_from_json(qa_to_json(qa)), qa)
        plain = Edit()
        self.assertEqual(edit_from_json(edit_to_json(plain)), plain)
        self.assertEqual(edit_from_json({"put": []}), plain)

        page = Page(items=(Obj("o1", "text", Box(0, 0, 10, 10), "正文"),), answers=(qa,))
        self.assertEqual(page_from_json(page_to_json(page)), page)
        with self.assertRaises(ValueError):
            item_from_json({"type": "unknown", "id": "x"})
        with self.assertRaises(ValueError):
            item_from_json({"type": "stroke", "id": "s", "points": []})


if __name__ == "__main__":
    unittest.main()
