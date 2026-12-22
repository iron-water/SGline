"""Evidence-check regression tests (out/paper semantics) using synthetic fixtures."""

from __future__ import annotations

import json
import tempfile
import unittest
from dataclasses import replace
from pathlib import Path

from sgpcheck import wire
from sgpcheck.evidence import check_paper
from sgpcheck.wire import AI, BACK, FRONT, USER
from tests import fixtures


def _by_name(reports):
    return {r.name: r for r in reports}


def _codes(report):
    return [f.code for f in report.failures]


def _rebuild(ink, answers, keep, fold, insert, back=None):
    paper = list(ink) + list(answers) + [keep, fold, insert]
    reopened = paper + ([fixtures.edit("ink", fixtures.T0 + 43_345, [back])] if back is not None else [])
    return {
        "ink.sgp": wire.build_log(ink),
        "paper.sgp": wire.build_log(paper),
        "reopened.sgp": wire.build_log(reopened),
    }


class PaperEvidenceTests(unittest.TestCase):
    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory(prefix="sgpcheck-evidence-")
        self.root = Path(self._tmp.name)

    def tearDown(self):
        self._tmp.cleanup()

    def _check(self, overrides=None, directory=None):
        directory = directory or self.root
        fixtures.write_paper(directory, overrides)
        reports = check_paper(directory, root=None, do_crosscheck=False)
        return reports, _by_name(reports)

    def test_fixture_shape_is_sane(self):
        self.assertLessEqual(len(fixtures.SHORT_ANSWER), 48)
        self.assertGreater(len(fixtures.LONG_ANSWER), 48)
        self.assertEqual(len(fixtures.back_stroke().points), 7)
        logs = fixtures.paper_logs()
        ink = wire.parse(logs["ink.sgp"])
        paper = wire.parse(logs["paper.sgp"])
        reopened = wire.parse(logs["reopened.sgp"])
        self.assertEqual((len(ink.frames), len(paper.frames), len(reopened.frames)), (2, 8, 9))
        self.assertTrue(logs["paper.sgp"].startswith(logs["ink.sgp"]))
        self.assertTrue(logs["reopened.sgp"].startswith(logs["paper.sgp"]))

    def test_clean_fixture_passes(self):
        reports, by_name = self._check()
        for name in ("ink.sgp", "paper.sgp", "reopened.sgp"):
            self.assertEqual(by_name[name].failures, [], f"{name}: {by_name[name].failures}")
        self.assertTrue(all(r.ok for r in reports))
        self.assertEqual(by_name["paper.sgp"].facts["scene"]["exportable"], 6)

    def test_missing_file_is_reported_not_passed(self):
        fixtures.write_paper(self.root)
        (self.root / "reopened.sgp").unlink()
        reports = check_paper(self.root, root=None, do_crosscheck=False)
        by_name = _by_name(reports)
        self.assertEqual(by_name["reopened.sgp"].status, "missing")
        self.assertIn("evidence.missing", _codes(by_name["reopened.sgp"]))
        self.assertFalse(any(r.ok for r in reports if r.name == "reopened.sgp"))

    def test_wrong_frame_count_fails(self):
        ink, answers, keep, fold, insert = fixtures.paper_edits()
        logs = fixtures.paper_logs()
        logs["paper.sgp"] = wire.build_log(ink + answers + [keep, fold])  # 7 frames, no insert
        logs["reopened.sgp"] = logs["paper.sgp"]
        _, by_name = self._check(logs)
        self.assertIn("frames.count", _codes(by_name["paper.sgp"]))
        self.assertIn("frames.actions", _codes(by_name["paper.sgp"]))

    def test_temporary_answer_marked_kept_fails(self):
        ink, answers, keep, fold, insert = fixtures.paper_edits()
        marked = answers[0].put[0]
        answers[0] = replace(answers[0], put=(replace(marked, kept=True),))
        _, by_name = self._check(_rebuild(ink, answers, keep, fold, insert, fixtures.back_stroke()))
        self.assertIn("answer[2].kept", _codes(by_name["paper.sgp"]))

    def test_long_answer_without_seam_fails(self):
        ink, answers, keep, fold, insert = fixtures.paper_edits()
        long = answers[2].put[0]
        answers[2] = replace(answers[2], put=(replace(long, seam=None),))
        _, by_name = self._check(_rebuild(ink, answers, keep, fold, insert, fixtures.back_stroke()))
        self.assertIn("answer[4].seam", _codes(by_name["paper.sgp"]))

    def test_green_on_user_stroke_fails(self):
        ink, answers, keep, fold, insert = fixtures.paper_edits()
        s1 = ink[0].put[0]
        ink[0] = replace(ink[0], put=(replace(s1, color=fixtures.GREEN),))
        _, by_name = self._check(_rebuild(ink, answers, keep, fold, insert, fixtures.back_stroke()))
        codes = _codes(by_name["paper.sgp"])
        self.assertIn("ink[0].color", codes)
        self.assertIn("evidence.green_only_ai", codes)

    def test_ai_stroke_without_green_fails(self):
        ink, answers, keep, fold, insert = fixtures.paper_edits()
        mark = answers[0].put[0]
        answers[0] = replace(answers[0], put=(replace(mark, color=fixtures.BLACK),))
        keep = replace(keep, put=(replace(keep.put[0], color=fixtures.BLACK),) + tuple(keep.put[1:]))
        _, by_name = self._check(_rebuild(ink, answers, keep, fold, insert, fixtures.back_stroke()))
        codes = _codes(by_name["paper.sgp"])
        self.assertIn("answer[2].green", codes)
        self.assertIn("evidence.green_only_ai", codes)

    def test_keep_with_different_ids_fails(self):
        ink, answers, keep, fold, insert = fixtures.paper_edits()
        renamed = replace(keep.put[0], id="S99")
        keep = replace(keep, put=(renamed,) + tuple(keep.put[1:]))
        _, by_name = self._check(_rebuild(ink, answers, keep, fold, insert, fixtures.back_stroke()))
        self.assertIn("keep.ids", _codes(by_name["paper.sgp"]))

    def test_keep_changing_more_than_kept_fails(self):
        ink, answers, keep, fold, insert = fixtures.paper_edits()
        keep = replace(keep, put=(replace(keep.put[0], kept=True, width=2.5),) + tuple(keep.put[1:]))
        _, by_name = self._check(_rebuild(ink, answers, keep, fold, insert, fixtures.back_stroke()))
        self.assertIn("keep.promote", _codes(by_name["paper.sgp"]))

    def test_fold_must_target_the_seam_answer(self):
        ink, answers, keep, fold, insert = fixtures.paper_edits()
        fold = replace(fold, put=(replace(fold.put[0], folded=False),))
        _, by_name = self._check(_rebuild(ink, answers, keep, fold, insert, fixtures.back_stroke()))
        self.assertIn("fold.folded", _codes(by_name["paper.sgp"]))

    def test_qa_id_must_match_effect_id(self):
        ink, answers, keep, fold, insert = fixtures.paper_edits()
        answers[1] = replace(answers[1], answer=replace(answers[1].answer, id="Q1:c9"))
        _, by_name = self._check(_rebuild(ink, answers, keep, fold, insert, fixtures.back_stroke()))
        codes = _codes(by_name["paper.sgp"])
        self.assertIn("answer[3].id", codes)
        self.assertIn("answer[3].calls_id", codes)

    def test_write_text_must_match_stored_body(self):
        ink, answers, keep, fold, insert = fixtures.paper_edits()
        answers[1] = replace(
            answers[1],
            answer=replace(
                answers[1].answer,
                calls=fixtures.calls("c1", "write", {"near": "L2", "text": "別的文字"}),
            ),
        )
        _, by_name = self._check(_rebuild(ink, answers, keep, fold, insert, fixtures.back_stroke()))
        self.assertIn("answer[3].text", _codes(by_name["paper.sgp"]))

    def test_reopened_must_extend_paper(self):
        ink, answers, keep, fold, insert = fixtures.paper_edits()
        paper = ink + answers + [keep, fold, insert]
        reopened = paper[1:] + [fixtures.edit("ink", fixtures.T0 + 43_345, [fixtures.back_stroke()])]
        logs = {
            "ink.sgp": wire.build_log(ink),
            "paper.sgp": wire.build_log(paper),
            "reopened.sgp": wire.build_log(reopened),
        }
        _, by_name = self._check(logs)
        codes = _codes(by_name["reopened.sgp"])
        self.assertIn("reopened.extends_paper", codes)
        self.assertIn("evidence.append_only", codes)

    def test_back_stroke_must_stay_on_the_back(self):
        ink, answers, keep, fold, insert = fixtures.paper_edits()
        front_back = replace(fixtures.back_stroke(), side=FRONT)
        _, by_name = self._check(_rebuild(ink, answers, keep, fold, insert, front_back))
        codes = _codes(by_name["reopened.sgp"])
        self.assertIn("back[8].side", codes)
        self.assertIn("scene.back", codes)
        self.assertIn("reopened.back_excluded", codes)

    def test_tail_in_evidence_fails(self):
        ink, answers, keep, fold, insert = fixtures.paper_edits()
        logs = _rebuild(ink, answers, keep, fold, insert, fixtures.back_stroke())
        logs["reopened.sgp"] = logs["reopened.sgp"][:-5]  # torn last frame
        _, by_name = self._check(logs)
        codes = _codes(by_name["reopened.sgp"])
        self.assertIn("spec.no_tail", codes)
        self.assertIn("frames.count", codes)

    def test_duplicate_frame_fails(self):
        ink, answers, keep, fold, insert = fixtures.paper_edits()
        paper = ink + answers + [keep, fold, insert, insert]  # same payload twice
        logs = {
            "ink.sgp": wire.build_log(ink),
            "paper.sgp": wire.build_log(paper),
            "reopened.sgp": wire.build_log(paper + [fixtures.edit("ink", fixtures.T0 + 43_345, [fixtures.back_stroke()])]),
        }
        _, by_name = self._check(logs)
        self.assertIn("spec.frames_unique", _codes(by_name["paper.sgp"]))

    def test_unclassified_file_is_a_warning(self):
        fixtures.write_paper(self.root)
        (self.root / "extra.sgp").write_bytes(wire.MAGIC)
        reports = check_paper(self.root, root=None, do_crosscheck=False)
        directory = reports[-1]
        self.assertEqual([f.code for f in directory.warnings], ["evidence.unclassified"])
        self.assertTrue(directory.ok)

    def test_reports_are_json_serialisable(self):
        reports, _ = self._check()
        document = {"format": "sgp-checks/1", "reports": [r.to_dict() for r in reports]}
        text = json.dumps(document, ensure_ascii=False, allow_nan=False)
        self.assertIn("ink.sgp", text)


if __name__ == "__main__":
    unittest.main()
