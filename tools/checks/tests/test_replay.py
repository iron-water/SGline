"""Replay and statistics regression tests."""

from __future__ import annotations

import unittest

from sgpcheck import wire
from sgpcheck.replay import apply_edit, exportable, history_stats, is_green, replay, scene_stats
from sgpcheck.wire import AI, BACK, FRONT, USER, Edit, Obj, QA, Stroke
from tests import fixtures


def _edit(action, time, put=(), remove=(), answer=None) -> Edit:
    return Edit(action, time, tuple(put), tuple(remove), answer)


class ReplayTests(unittest.TestCase):
    def setUp(self):
        self.a = fixtures.stroke("a", fixtures.line_points(2))
        self.b = fixtures.stroke("b", fixtures.line_points(3))

    def test_put_appends_in_order(self):
        log = wire.parse(wire.build_log([_edit("ink", 1, [self.a]), _edit("ink", 2, [self.b])]))
        page = replay(log)
        self.assertEqual([i.id for i in page.items], ["a", "b"])

    def test_put_with_same_id_replaces_in_place(self):
        log = wire.parse(wire.build_log([_edit("ink", 1, [self.a, self.b]), _edit("edit", 2, [self.a])]))
        page = replay(log)
        # removed then appended at the end: b survives, a moves to the tail
        self.assertEqual([i.id for i in page.items], ["b", "a"])

    def test_remove_deletes_named_items(self):
        log = wire.parse(wire.build_log([_edit("ink", 1, [self.a, self.b]), _edit("erase", 2, (), ["a"])]))
        self.assertEqual([i.id for i in replay(log).items], ["b"])

    def test_remove_and_put_same_id_in_one_edit(self):
        replacement = fixtures.stroke("a", fixtures.line_points(1))
        log = wire.parse(wire.build_log([_edit("ink", 1, [self.a, self.b]), _edit("edit", 2, [replacement], ["a"])]))
        page = replay(log)
        self.assertEqual([i.id for i in page.items], ["b", "a"])
        self.assertEqual(len(page.items[1].points), 1)

    def test_answer_is_appended_to_history(self):
        qa = QA("Q1:c0", "L2", "[]")
        log = wire.parse(wire.build_log([_edit("answer", 1, [self.a], answer=qa)]))
        self.assertEqual(replay(log).answers, (qa,))

    def test_apply_edit_matches_page_apply(self):
        page = apply_edit(replay(wire.parse(wire.build_log([_edit("ink", 1, [self.a])]))), _edit("erase", 2, (), ["a"]))
        self.assertEqual(page.items, ())

    def test_exportable_is_front_and_kept_only(self):
        front = fixtures.stroke("f", fixtures.line_points(1), side=FRONT)
        back = fixtures.stroke("b", fixtures.line_points(1), side=BACK)
        temporary = fixtures.stroke("t", fixtures.line_points(1), kept=False, author=AI, color=fixtures.GREEN)
        obj = fixtures.obj("o", "text", body="x")
        page = replay(wire.parse(wire.build_log([_edit("mix", 1, [front, back, temporary, obj])])))
        self.assertEqual([i.id for i in exportable(page)], ["f", "o"])

    def test_scene_and_history_stats(self):
        ink, answers, keep, fold, insert = fixtures.paper_edits()
        log = wire.parse(wire.build_log(ink + answers + [keep, fold, insert]))
        scene = scene_stats(replay(log))
        self.assertEqual(scene["items"], 6)
        self.assertEqual(scene["strokes"], 3)
        self.assertEqual(scene["objects"], 3)
        self.assertEqual(scene["user"], 3)
        self.assertEqual(scene["ai"], 3)
        self.assertEqual(scene["front"], 6)
        self.assertEqual(scene["temporary"], 0)
        self.assertEqual(scene["exportable"], 6)
        self.assertEqual(scene["answers"], 3)
        self.assertEqual(scene["points"], 6 + 2 + 33)
        self.assertEqual(
            history_stats(log),
            {"records": 8, "put_items": 10, "removed_ids": 0, "answers": 3},
        )

    def test_green_predicate_matches_the_palette(self):
        self.assertTrue(is_green(fixtures.GREEN))  # #ff00725a
        self.assertFalse(is_green(fixtures.BLACK))  # #ff232323
        self.assertFalse(is_green(fixtures.BLUE))  # #ff1d4ed8
        self.assertFalse(is_green(fixtures.HIGHLIGHT))  # #66ffc83d
        self.assertFalse(is_green(fixtures.argb(0xFFC62828)))  # red

    def test_stroke_box_adds_half_the_width(self):
        stroke = fixtures.stroke("s", [fixtures.pt(10.0, 20.0, 0)], width=2.0)
        self.assertEqual(stroke.box(), (9.0, 19.0, 11.0, 21.0))

    def test_kotlin_golden_scene(self):
        raw = bytes.fromhex(
            "534750310d0a1a0a3f000000c0ffffff0465646974809efa9ca20100000101057330303031000000"
            "01809efa9ca201000000232323ffcdcccc3f00018080a08a048080888d04808080f803000000008e"
            "2e9f3c43000000bcffffff0361736be49efa9ca20100000102056f30303031000000010474657874"
            "000020410000a0410000f0410000204201780000000001056130303031057330303031025b5d2609"
            "6834"
        )
        page = replay(wire.parse(raw))
        self.assertEqual([i.id for i in page.items], ["s0001", "o0001"])
        self.assertEqual(len(page.answers), 1)
        self.assertIsInstance(page.items[0], Stroke)
        self.assertIsInstance(page.items[1], Obj)


if __name__ == "__main__":
    unittest.main()
