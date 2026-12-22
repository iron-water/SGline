import json
import math
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from sgp.format import build_sgp_bytes  # noqa: E402
from sgp.scene import (  # noqa: E402
    PAGE_H,
    PAGE_W,
    Author,
    Box,
    Brush,
    Page,
    Side,
    Stroke,
    Tool,
    argb,
    replay,
)
from sgp.synth import (  # noqa: E402
    AI_GREEN,
    AI_GREEN_TEMP,
    BASE_SEED,
    BASE_TIME_MS,
    PRESET_NAMES,
    Inkpen,
    build_preset,
    supported_chars,
)

_CACHE = {}


def preset(name, seed=BASE_SEED):
    key = (name, seed)
    if key not in _CACHE:
        _CACHE[key] = tuple(build_preset(name, seed))
    return _CACHE[key]


class HandwritingPrimitiveTests(unittest.TestCase):
    def test_write_rejects_unsupported_and_newlines(self):
        pen = Inkpen(1)
        for text in ("中", "a\nb", "\n", "😀"):
            with self.assertRaises(ValueError, msg=repr(text)):
                pen.write(text, 100, 200, 20)
        self.assertEqual(pen.write("", 100, 200, 20), [])
        self.assertEqual(pen.write("   ", 100, 200, 20), [])

    def test_every_supported_char_writes_within_page(self):
        pen = Inkpen(7)
        brush = Brush(Tool.PEN, 0xFF232323, 1.2)
        chars = supported_chars()
        self.assertNotIn(" ", chars)
        self.assertIn("x", chars)
        self.assertIn("∫", chars)
        for ch in chars:
            inks = pen.write(ch, 120, 320, 20, brush)
            self.assertGreaterEqual(len(inks), 1, ch)
            for ink in inks:
                self.assertGreaterEqual(len(ink.points), 1)
                self.assertEqual(ink.points[0].ms, 0)
                for p in ink.points:
                    self.assertTrue(0.0 <= p.x <= PAGE_W, (ch, p))
                    self.assertTrue(0.0 <= p.y <= PAGE_H, (ch, p))
                    self.assertTrue(0.05 <= p.pressure <= 1.0, (ch, p.pressure))
                    self.assertTrue(-1.0 <= p.tilt <= 1.0, (ch, p.tilt))
                for a, b in zip(ink.points, ink.points[1:]):
                    self.assertGreater(b.ms, a.ms)

    def test_write_geometry_and_timeline(self):
        pen = Inkpen(3)
        inks = pen.write("x = 3", 100, 200, 20, Brush(Tool.PEN, 0xFF232323, 1.2))
        self.assertGreaterEqual(len(inks), 3)
        box = Box(
            min(p.x for ink in inks for p in ink.points),
            min(p.y for ink in inks for p in ink.points),
            max(p.x for ink in inks for p in ink.points),
            max(p.y for ink in inks for p in ink.points),
        )
        self.assertGreater(box.left, 90)
        self.assertLess(box.right, 180)
        self.assertGreater(box.top, 170)
        self.assertLess(box.bottom, 215)
        self.assertEqual(inks[0].started, BASE_TIME_MS)
        for ink in inks:
            self.assertEqual(ink.points[0].ms, 0)
            self.assertTrue(all(isinstance(p.ms, int) for p in ink.points))
        # whitespace advances the cursor
        pen2 = Inkpen(4)
        narrow = pen2.write("xx", 100, 200, 20)
        pen3 = Inkpen(4)
        wide = pen3.write("x x", 100, 200, 20)
        narrow_right = max(p.x for i in narrow for p in i.points)
        wide_right = max(p.x for i in wide for p in i.points)
        self.assertGreater(wide_right, narrow_right + 2.0)

    def test_circle_underline_arrow_check_highlight_cross_scribble(self):
        pen = Inkpen(11)
        brush = Brush(Tool.PEN, 0xFF232323, 1.2)

        circle = pen.circle(100, 100, 220, 180, brush)
        xs = [p.x for p in circle.points]
        ys = [p.y for p in circle.points]
        self.assertGreater(min(xs), 92)
        self.assertLess(max(xs), 228)
        self.assertGreater(min(ys), 92)
        self.assertLess(max(ys), 188)
        first, last = circle.points[0], circle.points[-1]
        self.assertLess(math.hypot(first.x - last.x, first.y - last.y), 60.0)
        self.assertGreater(len(circle.points), 40)

        underline = pen.underline(50, 250, 300, brush)
        self.assertLess(abs(underline.points[0].x - 50), 1.0)
        self.assertLess(abs(underline.points[-1].x - 250), 1.0)
        self.assertTrue(all(abs(p.y - 300) < 6 for p in underline.points))

        arrows = pen.arrow(60, 400, 200, 430, brush, curve=0.12, head=9)
        self.assertEqual(len(arrows), 3)
        tip_distance = min(
            math.hypot(p.x - 200, p.y - 430) for ink in arrows for p in ink.points
        )
        self.assertLess(tip_distance, 1.0)

        check = pen.check(100, 500, 18, brush)
        self.assertLess(math.hypot(check.points[-1].x - 118, check.points[-1].y - (500 - 0.52 * 18)), 1.2)

        hl_brush = Brush(Tool.HIGHLIGHTER, 0x66FFC83D, 10.0)
        highlight = pen.highlight(80, 240, 420, 264, hl_brush)
        self.assertEqual(len(highlight), 1)
        self.assertEqual(highlight[0].brush.tool, Tool.HIGHLIGHTER)
        hx = [p.x for p in highlight[0].points]
        self.assertGreater(max(hx) - min(hx), 420 - 80 - 2)
        self.assertTrue(all(0.05 <= p.pressure <= 1.0 for p in highlight[0].points))

        crosses = pen.cross(80, 600, 220, 640, Brush(Tool.PEN, 0xFFC62828, 1.2))
        self.assertEqual(len(crosses), 2)
        scribble = pen.scribble(60, 680, 260, 760, brush, loops=4)
        self.assertEqual(len(scribble), 1)
        self.assertGreater(len(scribble[0].points), 20)
        self.assertTrue(all(58 <= p.x <= 262 and 678 <= p.y <= 762 for p in scribble[0].points))

        dot = pen.dot(300, 300, brush)
        self.assertGreaterEqual(len(dot.points), 1)

    def test_determinism_and_seed_sensitivity(self):
        a = build_sgp_bytes(build_preset("derivation", 1234))
        b = build_sgp_bytes(build_preset("derivation", 1234))
        c = build_sgp_bytes(build_preset("derivation", 1235))
        self.assertEqual(a, b)
        self.assertNotEqual(a, c)
        for name in PRESET_NAMES:
            first = build_sgp_bytes(build_preset(name, 99))
            second = build_sgp_bytes(build_preset(name, 99))
            self.assertEqual(first, second, name)


class PresetInvariantTests(unittest.TestCase):
    def test_replay_invariants_for_all_presets(self):
        for name in PRESET_NAMES:
            edits = preset(name)
            self.assertGreater(len(edits), 0, name)
            page = Page()
            seen_qa = set()
            committed_answers = []
            last_time = None
            for idx, edit in enumerate(edits):
                if last_time is not None:
                    self.assertGreaterEqual(edit.time, last_time, (name, idx))
                last_time = edit.time
                self.assertTrue(edit.action, (name, idx))
                # removal ids must be live before the edit
                live_ids = [it.id for it in page.items]
                self.assertEqual(len(live_ids), len(set(live_ids)), (name, idx))
                for rid in edit.remove:
                    self.assertIn(rid, live_ids, (name, idx, rid))
                # put ids must be unique inside one edit
                put_ids = [it.id for it in edit.put]
                self.assertEqual(len(put_ids), len(set(put_ids)), (name, idx))
                if edit.answer is not None:
                    qa = edit.answer
                    self.assertNotIn(qa.id, seen_qa, (name, idx))
                    seen_qa.add(qa.id)
                    committed_answers.append(qa)
                    self.assertTrue(qa.target, (name, idx))
                    self.assertIn(qa.target, live_ids, (name, idx, qa.target))
                    json.loads(qa.calls)
                    # referenced item qa ids exist before or will exist by commit time
                    for it in edit.put:
                        self.assertIn(it.qa, seen_qa | {qa.id}, (name, idx, it.id))
                page = page.apply(edit)
                live_ids_after = [it.id for it in page.items]
                self.assertEqual(len(live_ids_after), len(set(live_ids_after)), (name, idx))
            final = replay(edits)
            self.assertEqual(final, page)
            # after all edits, every QA ever committed is in the history
            self.assertEqual([a.id for a in final.answers], [a.id for a in committed_answers])
            qa_ids = {a.id for a in final.answers}
            for it in final.items:
                if it.qa:
                    self.assertIn(it.qa, qa_ids, (name, it.id, it.qa))
            for qa in final.answers:
                json.loads(qa.calls)
                self.assertTrue(qa.calls.startswith("["))

    def test_geometry_pressure_time_and_brush_invariants(self):
        for name in PRESET_NAMES:
            page = replay(preset(name))
            for item in page.items:
                box = item.box
                self.assertGreaterEqual(box.left, 0.0, (name, item.id))
                self.assertGreaterEqual(box.top, 0.0, (name, item.id))
                self.assertLessEqual(box.right, PAGE_W, (name, item.id, box.right))
                self.assertLessEqual(box.bottom, PAGE_H, (name, item.id, box.bottom))
                if isinstance(item, Stroke):
                    self.assertGreater(len(item.points), 0)
                    self.assertIn(item.brush.tool, (Tool.PEN, Tool.HIGHLIGHTER), (name, item.id))
                    self.assertGreater(item.brush.width, 0.0)
                    first = item.points[0]
                    self.assertEqual(first.ms, 0, (name, item.id))
                    for p in item.points:
                        self.assertTrue(0.0 <= p.x <= PAGE_W, (name, item.id))
                        self.assertTrue(0.0 <= p.y <= PAGE_H, (name, item.id))
                        self.assertTrue(0.05 <= p.pressure <= 1.0, (name, item.id, p.pressure))
                        self.assertTrue(-1.0 <= p.tilt <= 1.0, (name, item.id, p.tilt))
                        self.assertTrue(math.isfinite(p.x) and math.isfinite(p.y))
                    for a, b in zip(item.points, item.points[1:]):
                        self.assertGreater(b.ms, a.ms, (name, item.id))
                    self.assertIsInstance(item.started, int)
                    self.assertGreaterEqual(item.started, BASE_TIME_MS - 10**9)

    def test_initial_stroke_edits_commit_at_pen_lift(self):
        for name in ("derivation", "draft", "notes", "dense"):
            edits = preset(name)
            seen = set()
            checked = 0
            for edit in edits:
                if (
                    len(edit.put) == 1
                    and isinstance(edit.put[0], Stroke)
                    and edit.put[0].id not in seen
                    and edit.answer is None
                    and not edit.remove
                    and edit.action in ("edit", "ask")
                ):
                    stroke = edit.put[0]
                    self.assertEqual(edit.time, stroke.started + stroke.points[-1].ms, (name, edit.time))
                    checked += 1
                seen.update(it.id for it in edit.put)
            self.assertGreater(checked, 10, name)

    def test_ai_color_and_privacy_rules(self):
        ai_colors = {argb(AI_GREEN), argb(AI_GREEN_TEMP)}
        for name in PRESET_NAMES:
            page = replay(preset(name))
            for item in page.items:
                if item.author == Author.AI and isinstance(item, Stroke):
                    self.assertIn(item.brush.color, ai_colors, (name, item.id))
                if item.author == Author.USER and isinstance(item, Stroke):
                    self.assertNotIn(item.brush.color, ai_colors, (name, item.id))
            exported = page.exportable()
            self.assertTrue(all(i.side == Side.FRONT and i.kept for i in exported), name)
            self.assertEqual(
                {i.id for i in exported},
                {i.id for i in page.items if i.side == Side.FRONT and i.kept},
            )

    def test_derivation_flow(self):
        edits = preset("derivation")
        page = replay(edits)
        self.assertEqual(len(page.answers), 1)
        self.assertGreaterEqual(sum(1 for i in page.items if i.author == Author.AI), 2)
        objs = [i for i in page.items if not isinstance(i, Stroke)]
        self.assertEqual(len(objs), 1)
        self.assertEqual(objs[0].kind, "text")
        self.assertEqual(objs[0].seam, 420.0)
        self.assertTrue(objs[0].kept)
        self.assertEqual(objs[0].qa, page.answers[0].id)
        lines = {i.line for i in page.items if isinstance(i, Stroke) and i.line}
        self.assertEqual(lines, {"l0001", "l0002", "l0003"})
        self.assertTrue(any(e.action == "ask" and e.answer is not None for e in edits))
        self.assertFalse(any(i.side == Side.BACK for i in page.items))

    def test_draft_flow_back_undo_erase_temporary(self):
        edits = preset("draft")
        page = replay(edits)
        back_items = [i for i in page.items if i.side == Side.BACK]
        temp_items = [i for i in page.items if not i.kept]
        self.assertGreater(len(back_items), 5)
        self.assertGreaterEqual(len(temp_items), 3)
        self.assertTrue(all(i.side == Side.FRONT for i in temp_items))
        self.assertTrue(all(i.author == Author.AI for i in temp_items))
        exported_ids = {i.id for i in page.exportable()}
        self.assertTrue(exported_ids.isdisjoint({i.id for i in back_items}))
        self.assertTrue(exported_ids.isdisjoint({i.id for i in temp_items}))
        actions = [e.action for e in edits]
        self.assertIn("undo", actions)
        self.assertIn("erase", actions)
        self.assertIn("ask", actions)
        undo_edits = [e for e in edits if e.action == "undo"]
        self.assertEqual(len(undo_edits), 1)
        self.assertEqual(len(undo_edits[0].remove), 6)  # h(2) =(2) ?(2) strokes
        self.assertTrue(all(rid not in {i.id for i in page.items} for rid in undo_edits[0].remove))
        # erased pattern (c = 6 + cross) no longer live
        self.assertTrue(all(rid not in exported_ids for e in edits if e.action == "erase" for rid in e.remove))
        self.assertEqual(len(page.answers), 1)
        self.assertTrue(any(not isinstance(i, Stroke) and i.seam == 430.0 and not i.kept for i in page.items))

    def test_notes_objects_highlighter_erase_and_keep_promotion(self):
        edits = preset("notes")
        page = replay(edits)
        kinds = {i.kind for i in page.items if not isinstance(i, Stroke)}
        self.assertEqual(kinds, {"text", "formula", "image"})
        highlighter = [i for i in page.items if isinstance(i, Stroke) and i.brush.tool == Tool.HIGHLIGHTER]
        self.assertGreaterEqual(len(highlighter), 1)
        self.assertEqual(len(page.answers), 2)
        self.assertTrue(all(a.kept for a in page.items))
        # the promotion edit replaced temp strokes by same-id darker kept strokes
        keep_edits = [e for e in edits if e.action == "keep"]
        self.assertEqual(len(keep_edits), 1)
        promoted = keep_edits[0].put
        self.assertGreaterEqual(len(promoted), 2)
        self.assertTrue(all(i.kept for i in promoted))
        self.assertTrue(all(isinstance(i, Stroke) and i.brush.color == argb(AI_GREEN) for i in promoted))
        for i in promoted:
            live = next(it for it in page.items if it.id == i.id)
            self.assertEqual(live, i)
        erase_edits = [e for e in edits if e.action == "erase"]
        self.assertEqual(len(erase_edits), 1)
        erased = set(erase_edits[0].remove)
        self.assertTrue(erased.isdisjoint({i.id for i in page.items if isinstance(i, Stroke)}))
        self.assertTrue(any(isinstance(i, Stroke) and i.line == "l0003" for i in page.items))

    def test_dense_preset_size(self):
        edits = preset("dense")
        page = replay(edits)
        strokes = [i for i in page.items if isinstance(i, Stroke)]
        self.assertGreaterEqual(len(strokes), 200)
        self.assertLessEqual(len(strokes), 700)
        self.assertGreaterEqual(sum(len(s.points) for s in strokes), 3000)
        self.assertLessEqual(sum(len(s.points) for s in strokes), 20000)
        self.assertTrue(all(i.author == Author.USER and i.side == Side.FRONT for i in page.items))
        self.assertEqual(len(page.answers), 0)
        self.assertTrue(all(isinstance(i, Stroke) for i in page.items))
        # every item is exported and within the page
        self.assertEqual(len(page.exportable()), len(page.items))
        self.assertTrue(any(s.brush.tool == Tool.HIGHLIGHTER for s in strokes))

    def test_page_sizes_stay_reasonable(self):
        limits = {"derivation": 30_000, "draft": 80_000, "notes": 80_000, "dense": 200_000}
        for name, limit in limits.items():
            data = build_sgp_bytes(preset(name))
            self.assertLess(len(data), limit, name)


if __name__ == "__main__":
    unittest.main()
