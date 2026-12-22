"""Command line for ``tools/checks`` (independent SGP v1 verifier)."""

from __future__ import annotations

import argparse
import sys
import unittest
from pathlib import Path
from typing import List, Optional, Sequence

from . import wire
from .checks import Report, check_spec, dumps, verify_facts
from .crosscheck import crosscheck_file
from .evidence import check_paper
from .stress import check_stress, default_paths

FORMAT = "sgp-checks/1"
CHECKS_ROOT = Path(__file__).resolve().parents[1]  # tools/checks
REPO_ROOT = CHECKS_ROOT.parents[1]  # repository root

EXIT_OK = 0
EXIT_IO = 1
EXIT_FORMAT = 2
EXIT_FAIL = 3
EXIT_MISSING = 4


def _display(path: Path) -> str:
    try:
        return path.resolve().relative_to(REPO_ROOT.resolve()).as_posix()
    except ValueError:
        return path.as_posix()


def _render_facts(report: Report) -> List[str]:
    facts = report.facts
    lines: List[str] = []
    if "status" in facts:
        lines.append(
            "status={status} frames={frames} bytes={bytes} good={good_bytes} tail={tail_bytes}".format(
                status=facts.get("status"),
                frames=facts.get("frames"),
                bytes=facts.get("bytes"),
                good_bytes=facts.get("good_bytes"),
                tail_bytes=facts.get("tail_bytes"),
            )
        )
    scene = facts.get("scene")
    if isinstance(scene, dict):
        lines.append("scene " + " ".join(f"{k}={v}" for k, v in scene.items()))
    history = facts.get("history")
    if isinstance(history, dict):
        lines.append("history " + " ".join(f"{k}={v}" for k, v in history.items()))
    if "sha256" in facts:
        lines.append(f"sha256={facts['sha256']}")
    return lines


def _print_report(report: Report, verbose: bool = False) -> None:
    counts = report.counts()
    state = "PASS" if report.ok else ("MISSING" if report.status == "missing" else "FAIL")
    if report.status == "format_error":
        state = "FORMAT-ERROR"
    print(f"== {report.name}  {state}  (fail={counts['fail']} warn={counts['warn']})")
    for line in _render_facts(report):
        print(f"   {line}")
    for finding in report.findings:
        if finding.severity == "fail":
            print(f"   [FAIL] {finding.code}: {finding.message}")
        elif finding.severity == "warn":
            print(f"   [WARN] {finding.code}: {finding.message}")
        elif verbose:
            print(f"   [info] {finding.code}: {finding.message}")


def _exit_code(reports: Sequence[Report]) -> int:
    if any(r.status == "format_error" for r in reports):
        return EXIT_FORMAT
    if any(r.status == "missing" for r in reports):
        return EXIT_MISSING
    if any(not r.ok for r in reports):
        return EXIT_FAIL
    return EXIT_OK


def _emit(reports: Sequence[Report], command: str, as_json: bool, verbose: bool) -> int:
    code = _exit_code(reports)
    if as_json:
        document = {
            "format": FORMAT,
            "command": command,
            "ok": code == EXIT_OK,
            "exit": code,
            "reports": [r.to_dict() for r in reports],
        }
        sys.stdout.write(dumps(document))
    else:
        for report in reports:
            _print_report(report, verbose=verbose)
        totals = {"fail": sum(len(r.failures) for r in reports), "warn": sum(len(r.warnings) for r in reports)}
        verdict = {EXIT_OK: "PASS", EXIT_FAIL: "FAIL", EXIT_MISSING: "MISSING", EXIT_FORMAT: "FORMAT-ERROR"}[code]
        print(f"summary: {len(reports)} report(s), fail={totals['fail']}, warn={totals['warn']} -> {verdict}")
    return code


# --------------------------------------------------------------------------- #
# Commands
# --------------------------------------------------------------------------- #


def cmd_verify(args: argparse.Namespace) -> int:
    reports: List[Report] = []
    io_failed = False
    for name in args.files:
        path = Path(name)
        report = Report(_display(path))
        if not path.is_file():
            print(f"error: file not found: {name}", file=sys.stderr)
            io_failed = True
            continue
        data = path.read_bytes()
        try:
            log = wire.parse(data)
        except wire.FormatError as exc:
            report.status = "format_error"
            report.fail("spec.parse", str(exc))
            report.facts["bytes"] = len(data)
            reports.append(report)
            continue
        report.facts.update(verify_facts(log))
        check_spec(report, log, require_no_tail=args.strict, require_unique_frames=args.strict)
        if not args.no_cross_check:
            crosscheck_file(path, log, REPO_ROOT, report)
        reports.append(report)
    if io_failed and not reports:
        return EXIT_IO
    code = _emit(reports, "verify", args.json, args.verbose)
    return EXIT_IO if io_failed and code == EXIT_OK else code


def cmd_paper(args: argparse.Namespace) -> int:
    directory = Path(args.dir) if args.dir else REPO_ROOT / "out" / "paper"
    reports = check_paper(directory, root=REPO_ROOT, do_crosscheck=not args.no_cross_check)
    if reports and reports[-1].name.endswith("/"):
        reports[-1].name = _display(directory) + "/"
    return _emit(reports, "paper", args.json, args.verbose)


def cmd_stress(args: argparse.Namespace) -> int:
    default_sgp, default_force = default_paths(REPO_ROOT)
    sgp_path = Path(args.sgp) if args.sgp else default_sgp
    force_path = Path(args.force_stop) if args.force_stop else default_force
    report = check_stress(sgp_path, force_path, root=REPO_ROOT, do_crosscheck=not args.no_cross_check)
    report.name = _display(sgp_path)
    if report.status == "missing" and not args.json:
        print(f"PENDING: {report.failures[0].message}")
    return _emit([report], "stress", args.json, args.verbose)


def cmd_selftest(args: argparse.Namespace) -> int:
    loader = unittest.TestLoader()
    suite = loader.discover(str(CHECKS_ROOT / "tests"), top_level_dir=str(CHECKS_ROOT))
    runner = unittest.TextTestRunner(verbosity=2 if args.verbose else 1, stream=sys.stdout)
    result = runner.run(suite)
    return EXIT_OK if result.wasSuccessful() else EXIT_FAIL


# --------------------------------------------------------------------------- #
# Parser
# --------------------------------------------------------------------------- #


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        prog="checks",
        description="Independent SGP v1 verifier and evidence checks for SGline.",
    )
    sub = parser.add_subparsers(dest="command", required=True)

    verify = sub.add_parser("verify", help="independent read-only verification of .sgp file(s)")
    verify.add_argument("files", nargs="+", help="path(s) to .sgp files (read-only)")
    verify.add_argument("--json", action="store_true", help="emit JSON (sgp-checks/1)")
    verify.add_argument("--strict", action="store_true", help="treat a truncatable tail / duplicate frame as failure")
    verify.add_argument("--no-cross-check", action="store_true", help="skip the black-box tools/sgp comparison")
    verify.add_argument("--verbose", action="store_true")
    verify.set_defaults(func=cmd_verify)

    paper = sub.add_parser("paper", help="assert the page-log evidence in out/paper/*.sgp")
    paper.add_argument("--dir", default=None, help="evidence directory (default: out/paper)")
    paper.add_argument("--json", action="store_true", help="emit JSON (sgp-checks/1)")
    paper.add_argument("--no-cross-check", action="store_true", help="skip the black-box tools/sgp comparison")
    paper.add_argument("--verbose", action="store_true")
    paper.set_defaults(func=cmd_paper)

    stress = sub.add_parser("stress", help="assert out/stress/after-20.sgp against force-stop.json")
    stress.add_argument("--sgp", default=None, help="page log (default: out/stress/after-20.sgp)")
    stress.add_argument("--force-stop", default=None, help="round record (default: out/stress/force-stop.json)")
    stress.add_argument("--json", action="store_true", help="emit JSON (sgp-checks/1)")
    stress.add_argument("--no-cross-check", action="store_true", help="skip the black-box tools/sgp comparison")
    stress.add_argument("--verbose", action="store_true")
    stress.set_defaults(func=cmd_stress)

    selftest = sub.add_parser("selftest", help="run the verifier's own regression tests")
    selftest.add_argument("--verbose", action="store_true")
    selftest.set_defaults(func=cmd_selftest)
    return parser


def main(argv: Optional[Sequence[str]] = None) -> int:
    for stream in (sys.stdout, sys.stderr):
        reconfigure = getattr(stream, "reconfigure", None)
        if reconfigure is not None:
            try:
                reconfigure(encoding="utf-8")
            except (ValueError, OSError):
                pass
    parser = build_parser()
    args = parser.parse_args(argv)
    return int(args.func(args))


if __name__ == "__main__":  # pragma: no cover
    raise SystemExit(main())
