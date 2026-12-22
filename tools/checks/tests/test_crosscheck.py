"""Live cross-check against tools/sgp and the real evidence files.

These tests only run when the repository artefacts exist; they never write to
them.
"""

from __future__ import annotations

import unittest
from pathlib import Path

from sgpcheck import wire
from sgpcheck.checks import Report, check_spec
from sgpcheck.crosscheck import crosscheck_file, entry_point
from sgpcheck.evidence import check_paper

REPO = Path(__file__).resolve().parents[3]
ENTRY = entry_point(REPO)


@unittest.skipUnless(ENTRY.is_file(), "tools/sgp is absent")
class LiveCrossCheckTests(unittest.TestCase):
    def test_paper_evidence_passes_with_crosscheck(self):
        directory = REPO / "out" / "paper"
        if not (directory / "paper.sgp").is_file():
            self.skipTest("out/paper evidence is absent")
        reports = check_paper(directory, root=REPO, do_crosscheck=True)
        for report in reports:
            self.assertEqual(report.failures, [], f"{report.name}: {report.failures}")
        self.assertTrue(all(r.ok for r in reports))

    def test_tools_sgp_samples_agree(self):
        samples = REPO / "tools" / "sgp" / "out"
        names = ("derivation.sgp", "draft.sgp", "notes.sgp", "dense.sgp")
        present = [name for name in names if (samples / name).is_file()]
        if not present:
            self.skipTest("tools/sgp/out samples are absent")
        for name in present:
            path = samples / name
            log = wire.parse(path.read_bytes())
            report = Report(name)
            check_spec(report, log)
            crosscheck_file(path, log, REPO, report)
            self.assertEqual(report.failures, [], f"{name}: {report.failures}")

    def test_kotlin_golden_agrees_with_tools_sgp(self):
        raw = bytes.fromhex(
            "534750310d0a1a0a3f000000c0ffffff0465646974809efa9ca20100000101057330303031000000"
            "01809efa9ca201000000232323ffcdcccc3f00018080a08a048080888d04808080f803000000008e"
            "2e9f3c43000000bcffffff0361736be49efa9ca20100000102056f30303031000000010474657874"
            "000020410000a0410000f0410000204201780000000001056130303031057330303031025b5d2609"
            "6834"
        )
        import tempfile

        with tempfile.TemporaryDirectory(prefix="sgpcheck-golden-") as scratch:
            path = Path(scratch) / "golden.sgp"
            path.write_bytes(raw)
            log = wire.parse(raw)
            report = Report("golden.sgp")
            check_spec(report, log)
            crosscheck_file(path, log, REPO, report)
            self.assertEqual(report.failures, [], report.failures)


if __name__ == "__main__":
    unittest.main()
