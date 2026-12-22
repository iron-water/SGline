"""CLI regression tests (exit codes, JSON envelope, pending evidence)."""

from __future__ import annotations

import json
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

from sgpcheck import wire
from tests import fixtures

REPO = Path(__file__).resolve().parents[3]
RUN = REPO / "tools" / "checks" / "run.py"


def _run(*args: str) -> subprocess.CompletedProcess:
    return subprocess.run(
        [sys.executable, str(RUN), *args],
        capture_output=True,
        text=True,
        encoding="utf-8",
        errors="replace",
        timeout=120,
    )


class CliTests(unittest.TestCase):
    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory(prefix="sgpcheck-cli-")
        self.root = Path(self._tmp.name)

    def tearDown(self):
        self._tmp.cleanup()

    def test_verify_ok_file_exits_zero(self):
        fixtures.write_paper(self.root)
        completed = _run("verify", str(self.root / "paper.sgp"), "--json", "--no-cross-check")
        self.assertEqual(completed.returncode, 0, completed.stdout + completed.stderr)
        document = json.loads(completed.stdout)
        self.assertEqual(document["format"], "sgp-checks/1")
        self.assertTrue(document["ok"])
        report = document["reports"][0]
        self.assertEqual(report["facts"]["frames"], 8)
        self.assertEqual(report["facts"]["status"], "ok")

    def test_verify_tail_is_a_warning_unless_strict(self):
        data = fixtures.paper_logs()["ink.sgp"]
        torn = self.root / "torn.sgp"
        torn.write_bytes(data[:-4])
        loose = _run("verify", str(torn), "--no-cross-check")
        self.assertEqual(loose.returncode, 0, loose.stdout)
        self.assertIn("spec.tail", loose.stdout)
        strict = _run("verify", str(torn), "--strict", "--no-cross-check")
        self.assertEqual(strict.returncode, 3, strict.stdout)
        self.assertIn("spec.no_tail", strict.stdout)

    def test_verify_format_error_exits_two(self):
        broken = self.root / "broken.sgp"
        broken.write_bytes(b"NOTSGP!!" + b"\x00" * 16)
        completed = _run("verify", str(broken), "--json", "--no-cross-check")
        self.assertEqual(completed.returncode, 2, completed.stdout)
        document = json.loads(completed.stdout)
        self.assertEqual(document["exit"], 2)
        self.assertEqual(document["reports"][0]["status"], "format_error")

    def test_verify_missing_file_exits_one(self):
        completed = _run("verify", str(self.root / "absent.sgp"), "--no-cross-check")
        self.assertEqual(completed.returncode, 1, completed.stdout + completed.stderr)

    def test_paper_passes_on_a_clean_directory(self):
        fixtures.write_paper(self.root)
        completed = _run("paper", "--dir", str(self.root), "--no-cross-check", "--json")
        self.assertEqual(completed.returncode, 0, completed.stdout + completed.stderr)
        document = json.loads(completed.stdout)
        self.assertTrue(document["ok"])
        self.assertEqual(len(document["reports"]), 4)

    def test_paper_missing_evidence_exits_four(self):
        completed = _run("paper", "--dir", str(self.root), "--no-cross-check", "--json")
        self.assertEqual(completed.returncode, 4, completed.stdout + completed.stderr)
        document = json.loads(completed.stdout)
        self.assertFalse(document["ok"])
        self.assertEqual(document["exit"], 4)

    def test_paper_failure_exits_three(self):
        logs = fixtures.paper_logs()
        logs["paper.sgp"] = logs["ink.sgp"]
        fixtures.write_paper(self.root, logs)
        completed = _run("paper", "--dir", str(self.root), "--no-cross-check", "--json")
        self.assertEqual(completed.returncode, 3, completed.stdout + completed.stderr)

    def test_stress_pending_and_passing(self):
        missing = _run(
            "stress",
            "--sgp",
            str(self.root / "after-20.sgp"),
            "--force-stop",
            str(self.root / "force-stop.json"),
            "--no-cross-check",
            "--json",
        )
        self.assertEqual(missing.returncode, 4, missing.stdout + missing.stderr)
        self.assertEqual(json.loads(missing.stdout)["exit"], 4)

        fixtures.write_stress(self.root)
        passing = _run(
            "stress",
            "--sgp",
            str(self.root / "after-20.sgp"),
            "--force-stop",
            str(self.root / "force-stop.json"),
            "--no-cross-check",
            "--json",
        )
        self.assertEqual(passing.returncode, 0, passing.stdout + passing.stderr)
        document = json.loads(passing.stdout)
        self.assertTrue(document["ok"])
        self.assertEqual(document["reports"][0]["facts"]["scene"]["strokes"], 20)

    def test_stress_failure_exits_three(self):
        data, entries = fixtures.write_stress(self.root)
        entries[0]["bytes"] = 999
        (self.root / "force-stop.json").write_text(json.dumps(entries), encoding="utf-8")
        completed = _run(
            "stress",
            "--sgp",
            str(self.root / "after-20.sgp"),
            "--force-stop",
            str(self.root / "force-stop.json"),
            "--no-cross-check",
        )
        self.assertEqual(completed.returncode, 3, completed.stdout)
        self.assertIn("force_stop[0].boundary", completed.stdout)

    def test_help_lists_commands(self):
        completed = _run("--help")
        self.assertEqual(completed.returncode, 0, completed.stdout + completed.stderr)
        for command in ("verify", "paper", "stress", "selftest"):
            self.assertIn(command, completed.stdout)


if __name__ == "__main__":
    unittest.main()
