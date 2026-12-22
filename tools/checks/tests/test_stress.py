"""Stress-evidence regression tests (after-20.sgp + force-stop.json)."""

from __future__ import annotations

import json
import tempfile
import unittest
from dataclasses import replace
from pathlib import Path

from sgpcheck import wire
from sgpcheck.stress import check_stress
from sgpcheck.wire import AI, BACK, USER
from tests import fixtures


def _codes(report):
    return [f.code for f in report.failures]


class StressEvidenceTests(unittest.TestCase):
    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory(prefix="sgpcheck-stress-")
        self.root = Path(self._tmp.name)

    def tearDown(self):
        self._tmp.cleanup()

    def _write(self, data: bytes, entries=None, name_sgp="after-20.sgp", name_json="force-stop.json"):
        sgp = self.root / name_sgp
        force = self.root / name_json
        sgp.write_bytes(data)
        if entries is None:
            entries = fixtures.stress_entries(data)
        if entries is not False:
            force.write_text(json.dumps(entries, indent=2), encoding="utf-8")
        return sgp, force

    def _check(self, data: bytes, entries=None):
        sgp, force = self._write(data, entries)
        return check_stress(sgp, force, root=None, do_crosscheck=False)

    def test_clean_fixture_passes(self):
        data, entries = fixtures.write_stress(self.root)
        report = check_stress(self.root / "after-20.sgp", self.root / "force-stop.json", root=None, do_crosscheck=False)
        self.assertEqual(report.failures, [])
        self.assertEqual(report.warnings, [])
        self.assertTrue(report.ok)
        self.assertEqual(report.facts["scene"]["strokes"], 20)
        self.assertEqual(report.facts["round_bytes"], entries and [e["bytes"] for e in entries])
        self.assertEqual(len(entries), 20)

    def test_missing_sgp_is_pending_not_passed(self):
        fixtures.write_stress(self.root)
        (self.root / "after-20.sgp").unlink()
        report = check_stress(self.root / "after-20.sgp", self.root / "force-stop.json", root=None, do_crosscheck=False)
        self.assertEqual(report.status, "missing")
        self.assertFalse(report.ok)
        self.assertIn("evidence.missing", _codes(report))

    def test_missing_force_stop_is_a_failure(self):
        data, _ = fixtures.write_stress(self.root)
        report = check_stress(self.root / "after-20.sgp", self.root / "force-stop.json", root=None, do_crosscheck=False)
        self.assertTrue(report.ok)
        (self.root / "force-stop.json").unlink()
        report = check_stress(self.root / "after-20.sgp", self.root / "force-stop.json", root=None, do_crosscheck=False)
        self.assertIn("force_stop.missing", _codes(report))

    def test_nineteen_frames_fail(self):
        data = wire.build_log(fixtures.stress_edits(19))
        report = self._check(data)
        codes = _codes(report)
        self.assertIn("frames.count", codes)
        self.assertIn("scene.strokes", codes)
        self.assertIn("force_stop.rounds", codes)

    def test_twenty_one_frames_fail(self):
        data = wire.build_log(fixtures.stress_edits(21))
        report = self._check(data)
        self.assertIn("frames.count", _codes(report))
        self.assertIn("force_stop.rounds", _codes(report))

    def test_torn_tail_fails(self):
        data, _ = fixtures.write_stress(self.root)
        torn = data[:-7]
        report = self._check(torn)
        codes = _codes(report)
        self.assertIn("spec.no_tail", codes)
        self.assertIn("frames.count", codes)

    def test_duplicate_frame_fails(self):
        edits = fixtures.stress_edits(19)
        edits.append(edits[-1])  # identical payload twice
        report = self._check(wire.build_log(edits))
        codes = _codes(report)
        self.assertIn("spec.frames_unique", codes)
        self.assertIn("strokes.ids_unique", codes)
        self.assertIn("strokes.started_unique", codes)

    def test_two_strokes_in_one_frame_fails(self):
        edits = fixtures.stress_edits(20)
        first = edits[0]
        second = edits[1]
        edits[0] = replace(first, put=first.put + second.put)
        edits.pop(1)
        report = self._check(wire.build_log(edits))
        self.assertIn("frame[0].put_count", _codes(report))

    def test_ai_stroke_fails(self):
        edits = fixtures.stress_edits(20)
        edits[3] = replace(edits[3], put=(replace(edits[3].put[0], author=AI, color=fixtures.GREEN),))
        report = self._check(wire.build_log(edits))
        codes = _codes(report)
        self.assertIn("frame[3].author", codes)
        self.assertIn("scene.user", codes)
        self.assertIn("scene.ai", codes)

    def test_back_side_stroke_fails(self):
        edits = fixtures.stress_edits(20)
        edits[5] = replace(edits[5], put=(replace(edits[5].put[0], side=BACK),))
        report = self._check(wire.build_log(edits))
        codes = _codes(report)
        self.assertIn("frame[5].side", codes)
        self.assertIn("scene.front", codes)
        self.assertIn("scene.back", codes)

    def test_unexpected_answer_record_fails(self):
        edits = fixtures.stress_edits(20)
        edits[2] = replace(edits[2], answer=wire.QA("Q1:c0", "L2", "[]"))
        report = self._check(wire.build_log(edits))
        codes = _codes(report)
        self.assertIn("frame[2].answer", codes)
        self.assertIn("history.answers", codes)

    def test_force_stop_bytes_must_hit_frame_boundaries(self):
        data = wire.build_log(fixtures.stress_edits(20))
        entries = fixtures.stress_entries(data)
        entries[7]["bytes"] += 1
        report = self._check(data, entries)
        self.assertIn("force_stop[7].boundary", _codes(report))

    def test_force_stop_must_grow_and_end_at_file_size(self):
        data = wire.build_log(fixtures.stress_edits(20))
        entries = fixtures.stress_entries(data)
        entries[-1]["bytes"] -= 10
        report = self._check(data, entries)
        codes = _codes(report)
        self.assertIn("force_stop[19].boundary", codes)
        self.assertIn("force_stop.final_size", codes)

    def test_force_stop_flags_must_be_true(self):
        data = wire.build_log(fixtures.stress_edits(20))
        entries = fixtures.stress_entries(data)
        entries[4]["prefix"] = False
        entries[6]["reopened"] = False
        report = self._check(data, entries)
        codes = _codes(report)
        self.assertIn("force_stop[4].prefix", codes)
        self.assertIn("force_stop[6].reopened", codes)

    def test_force_stop_rounds_must_be_sequential(self):
        data = wire.build_log(fixtures.stress_edits(20))
        entries = fixtures.stress_entries(data)
        entries[9]["round"] = 11
        report = self._check(data, entries)
        self.assertIn("force_stop[9].round", _codes(report))

    def test_force_stop_invalid_json_fails(self):
        sgp, force = self._write(wire.build_log(fixtures.stress_edits(20)), entries=False)
        force.write_text("{not json", encoding="utf-8")
        report = check_stress(sgp, force, root=None, do_crosscheck=False)
        self.assertIn("force_stop.json", _codes(report))

    def test_non_monotonic_ms_is_only_a_warning(self):
        edits = fixtures.stress_edits(20)
        stroke = edits[1].put[0]
        points = list(stroke.points)
        points[1] = replace(points[1], ms=points[0].ms)
        edits[1] = replace(edits[1], put=(replace(stroke, points=tuple(points)),))
        report = self._check(wire.build_log(edits))
        self.assertTrue(report.ok, report.failures)
        self.assertIn("frame[1].ms_monotonic", [f.code for f in report.warnings])

    def test_report_is_json_serialisable(self):
        report = self._check(wire.build_log(fixtures.stress_edits(20)))
        text = json.dumps(report.to_dict(), ensure_ascii=False, allow_nan=False)
        self.assertIn("round_bytes", text)


if __name__ == "__main__":
    unittest.main()
