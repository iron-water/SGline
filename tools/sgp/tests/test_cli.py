import json
import re
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

TOOLS_SGP = Path(__file__).resolve().parents[1]
RUNNER = TOOLS_SGP / "run.py"


def run_cli(*args, cwd=None):
    proc = subprocess.run(
        [sys.executable, str(RUNNER), *args],
        cwd=str(cwd) if cwd else None,
        capture_output=True,
        text=True,
        encoding="utf-8",
        errors="replace",
        timeout=120,
    )
    return proc


class CliTests(unittest.TestCase):
    def test_generate_export_verify_end_to_end(self):
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            proc = run_cli("generate", "--out", str(tmp_path), "--seed", "77", "--preset", "derivation",
                           "--preset", "draft")
            self.assertEqual(proc.returncode, 0, proc.stderr)
            summary = json.loads(proc.stdout)
            self.assertEqual(summary["seed"], 77)
            self.assertEqual([s["name"] for s in summary["samples"]], ["derivation", "draft"])
            manifest = json.loads((tmp_path / "manifest.json").read_text(encoding="utf-8"))
            self.assertEqual(manifest["format"], "sgp-samples/1")
            self.assertEqual(manifest["seed"], 77)
            self.assertEqual([s["name"] for s in manifest["samples"]], ["derivation", "draft"])
            for sample in manifest["samples"]:
                sgp_path = tmp_path / sample["sgp"]
                json_path = tmp_path / sample["json"]
                self.assertTrue(sgp_path.is_file())
                self.assertTrue(json_path.is_file())
                self.assertEqual(sgp_path.stat().st_size, sample["bytes"])
                import hashlib

                self.assertEqual(hashlib.sha256(sgp_path.read_bytes()).hexdigest(), sample["sha256"])
                public = json.loads(json_path.read_text(encoding="utf-8"))
                self.assertEqual(public["format"], "sgp-export/1")
                self.assertEqual(public["scope"], "export")
                self.assertEqual(public["width"], 595.0)
                self.assertEqual(public["height"], 842.0)
                self.assertTrue(all(i["side"] == "FRONT" and i["kept"] for i in public["items"]))
                # generated JSON must not leak absolute local paths
                text = json_path.read_text(encoding="utf-8")
                self.assertNotIn("C:\\", text)
                self.assertNotIn(tmp, text)
                # verify reports ok and matching frame count
                ver = run_cli("verify", str(sgp_path))
                self.assertEqual(ver.returncode, 0, ver.stderr)
                report = json.loads(ver.stdout)
                self.assertTrue(report["ok"])
                self.assertEqual(report["status"], "ok")
                self.assertEqual(report["frames"], sample["records"])
                self.assertEqual(report["scene"], sample["scene"])
                self.assertEqual(report["sha256"], sample["sha256"])
                # export to stdout equals generated public JSON
                exp = run_cli("export", str(sgp_path))
                self.assertEqual(exp.returncode, 0, exp.stderr)
                self.assertEqual(json.loads(exp.stdout), public)
                # export to file
                out_json = tmp_path / f"reexport-{sample['name']}.json"
                exp2 = run_cli("export", str(sgp_path), "--out", str(out_json))
                self.assertEqual(exp2.returncode, 0, exp2.stderr)
                exp_summary = json.loads(exp2.stdout)
                self.assertEqual(exp_summary["file"], out_json.name)
                self.assertEqual(exp_summary["scope"], "export")
                self.assertEqual(json.loads(out_json.read_text(encoding="utf-8")), public)
                # local export carries history and answers
                loc = run_cli("export", str(sgp_path), "--local")
                self.assertEqual(loc.returncode, 0, loc.stderr)
                local_doc = json.loads(loc.stdout)
                self.assertEqual(local_doc["scope"], "local")
                self.assertEqual(len(local_doc["edits"]), sample["records"])
                self.assertEqual(len(local_doc["page"]["answers"]), sample["scene"]["answers"])
                self.assertNotIn(str(tmp_path), loc.stdout)

    def test_truncated_tail_still_exports_and_verify_reports_it(self):
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            gen = run_cli("generate", "--out", str(tmp_path), "--preset", "derivation")
            self.assertEqual(gen.returncode, 0, gen.stderr)
            full = (tmp_path / "derivation.sgp").read_bytes()
            tail_sgp = tmp_path / "tail.sgp"
            tail_sgp.write_bytes(full[:-4])
            ver = run_cli("verify", str(tail_sgp))
            self.assertEqual(ver.returncode, 0, ver.stderr)
            report = json.loads(ver.stdout)
            self.assertTrue(report["ok"])
            self.assertEqual(report["status"], "tail")
            self.assertEqual(report["tail_bytes"], report["bytes"] - report["good_bytes"])
            self.assertGreaterEqual(report["tail_bytes"], 4)
            self.assertEqual(report["frames"], 30)
            self.assertEqual(report["tail"]["bytes"], report["tail_bytes"])
            exp = run_cli("export", str(tail_sgp))
            self.assertEqual(exp.returncode, 0, exp.stderr)
            self.assertIn("warning", exp.stderr)
            self.assertIn("trailing", exp.stderr)
            # only the final Q&A frame was cut: exported items match the full file
            full_doc = json.loads((tmp_path / "derivation.json").read_text(encoding="utf-8"))
            self.assertEqual(json.loads(exp.stdout), full_doc)

    def test_empty_and_corrupt_inputs(self):
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            empty = tmp_path / "empty.sgp"
            empty.write_bytes(b"")
            ver = run_cli("verify", str(empty))
            self.assertEqual(ver.returncode, 0, ver.stderr)
            report = json.loads(ver.stdout)
            self.assertEqual(report["status"], "empty")
            self.assertEqual(report["frames"], 0)
            exp = run_cli("export", str(empty))
            self.assertEqual(exp.returncode, 0, exp.stderr)
            doc = json.loads(exp.stdout)
            self.assertEqual(doc["items"], [])

            bad = tmp_path / "bad.sgp"
            bad.write_bytes(b"XXXX")
            ver2 = run_cli("verify", str(bad))
            self.assertEqual(ver2.returncode, 2)
            report2 = json.loads(ver2.stdout)
            self.assertFalse(report2["ok"])
            self.assertIn("error", report2)
            exp2 = run_cli("export", str(bad))
            self.assertEqual(exp2.returncode, 1)
            self.assertIn("error", exp2.stderr)

            prefix = tmp_path / "prefix.sgp"
            prefix.write_bytes(b"SGP1")
            ver3 = run_cli("verify", str(prefix))
            self.assertEqual(ver3.returncode, 0, ver3.stderr)
            report3 = json.loads(ver3.stdout)
            self.assertEqual(report3["status"], "signature_prefix")
            self.assertEqual(report3["tail"]["bytes"], 4)

    def test_missing_file_and_module_entry(self):
        with tempfile.TemporaryDirectory() as tmp:
            missing = str(Path(tmp) / "nope.sgp")
            ver = run_cli("verify", missing)
            self.assertEqual(ver.returncode, 1)
            self.assertIn("not found", ver.stderr)
            exp = run_cli("export", missing)
            self.assertEqual(exp.returncode, 1)
            self.assertIn("not found", exp.stderr)
        # package entry point `python -m sgp` from tools/sgp
        proc = subprocess.run(
            [sys.executable, "-m", "sgp", "--help"],
            cwd=str(TOOLS_SGP),
            capture_output=True,
            text=True,
            encoding="utf-8",
            timeout=60,
        )
        self.assertEqual(proc.returncode, 0, proc.stderr)
        self.assertIn("generate", proc.stdout)
        self.assertIn("export", proc.stdout)
        self.assertIn("verify", proc.stdout)

    def test_help_and_unknown_preset(self):
        proc = run_cli("--help")
        self.assertEqual(proc.returncode, 0)
        self.assertIn("SGP v1", proc.stdout)
        proc2 = run_cli("generate", "--preset", "nope")
        self.assertNotEqual(proc2.returncode, 0)

    def test_generated_files_stay_relative_only(self):
        proc = run_cli("--help")
        self.assertNotIn("C:\\Projects", proc.stdout)
        self.assertIsNone(re.search(r"[A-Z]:\\\\", proc.stdout))


if __name__ == "__main__":
    unittest.main()
