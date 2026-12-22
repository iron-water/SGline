"""Command line entry for tools/sgp: generate, export, verify."""

from __future__ import annotations

import argparse
import hashlib
import json
import sys
from pathlib import Path
from typing import Any, Dict, List, Optional, Sequence

from .export import (
    SAMPLE_MANIFEST_FORMAT,
    VERIFY_FORMAT,
    export_local,
    export_public,
    history_stats,
    page_stats,
    verify_report,
)
from .format import SgpFormatError, build_sgp_bytes, read_sgp_bytes
from .scene import replay
from .synth import BASE_SEED, PRESET_NAMES, build_preset

DEFAULT_OUT_DIR = Path(__file__).resolve().parents[1] / "out"


def _dump_json(document: Any, indent: int = 2) -> str:
    return json.dumps(document, ensure_ascii=False, indent=indent, allow_nan=False) + "\n"


def _write_text(path: Path, text: str) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(text, encoding="utf-8", newline="\n")


def _read_file(path: Path) -> bytes:
    return path.read_bytes()


def _rel(path: Path) -> str:
    import os

    try:
        return os.path.relpath(str(path), str(Path.cwd()))
    except ValueError:
        return path.name


def cmd_generate(args: argparse.Namespace) -> int:
    out_dir = Path(args.out) if args.out else DEFAULT_OUT_DIR
    out_dir.mkdir(parents=True, exist_ok=True)
    names = args.preset if args.preset else list(PRESET_NAMES)
    samples: List[Dict[str, Any]] = []
    for name in names:
        edits = build_preset(name, args.seed)
        page = replay(edits)
        data = build_sgp_bytes(edits)
        sgp_path = out_dir / f"{name}.sgp"
        sgp_path.write_bytes(data)
        public = export_public(page)
        json_path = out_dir / f"{name}.json"
        _write_text(json_path, _dump_json(public))
        samples.append(
            {
                "name": name,
                "sgp": sgp_path.name,
                "json": json_path.name,
                "bytes": len(data),
                "sha256": hashlib.sha256(data).hexdigest(),
                "records": len(edits),
                "history": history_stats(edits),
                "scene": page_stats(page),
            }
        )
    manifest = {
        "format": SAMPLE_MANIFEST_FORMAT,
        "seed": args.seed,
        "samples": samples,
    }
    manifest_path = out_dir / "manifest.json"
    _write_text(manifest_path, _dump_json(manifest))
    summary = {
        "out": _rel(out_dir),
        "seed": args.seed,
        "samples": [
            {
                "name": s["name"],
                "sgp": s["sgp"],
                "json": s["json"],
                "bytes": s["bytes"],
                "records": s["records"],
            }
            for s in samples
        ],
    }
    sys.stdout.write(_dump_json(summary))
    return 0


def cmd_export(args: argparse.Namespace) -> int:
    path = Path(args.file)
    try:
        data = _read_file(path)
    except FileNotFoundError:
        print(f"error: file not found: {args.file}", file=sys.stderr)
        return 1
    except OSError as exc:
        print(f"error: cannot read {args.file}: {exc}", file=sys.stderr)
        return 1
    try:
        result = read_sgp_bytes(data)
    except SgpFormatError as exc:
        print(f"error: {exc}", file=sys.stderr)
        return 1
    if result.tail_bytes:
        print(
            f"warning: {result.tail_bytes} trailing byte(s) after offset {result.good_bytes} "
            f"ignored ({result.tail_reason})",
            file=sys.stderr,
        )
    page = replay(result.edits)
    document = export_local(result.edits, page) if args.local else export_public(page)
    text = _dump_json(document, args.indent)
    if args.out:
        out_path = Path(args.out)
        _write_text(out_path, text)
        summary = {
            "file": out_path.name,
            "scope": document["scope"],
            "records": len(result.edits),
            "tail_bytes": result.tail_bytes,
        }
        print(_dump_json(summary), end="")
    else:
        sys.stdout.write(text)
    return 0


def cmd_verify(args: argparse.Namespace) -> int:
    path = Path(args.file)
    try:
        data = _read_file(path)
    except FileNotFoundError:
        print(f"error: file not found: {args.file}", file=sys.stderr)
        return 1
    except OSError as exc:
        print(f"error: cannot read {args.file}: {exc}", file=sys.stderr)
        return 1
    try:
        result = read_sgp_bytes(data)
    except SgpFormatError as exc:
        report = {
            "format": VERIFY_FORMAT,
            "file": path.name,
            "ok": False,
            "error": str(exc),
        }
        sys.stdout.write(_dump_json(report))
        return 2
    report = verify_report(file_name=path.name, data=data, result=result)
    sys.stdout.write(_dump_json(report))
    return 0


def _build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        prog="sgp",
        description="SGline SGP v1 sample generator, JSON exporter and read-only verifier.",
    )
    sub = parser.add_subparsers(dest="command", required=True)

    gen = sub.add_parser("generate", help="generate synthetic .sgp samples and public JSON exports")
    gen.add_argument("--out", default=None, help="output directory (default: tools/sgp/out)")
    gen.add_argument("--seed", type=int, default=BASE_SEED, help=f"PRNG seed (default {BASE_SEED})")
    gen.add_argument(
        "--preset",
        action="append",
        choices=list(PRESET_NAMES),
        help="preset to generate (repeatable; default: all)",
    )
    gen.set_defaults(func=cmd_generate)

    exp = sub.add_parser("export", help="export a .sgp page log to JSON")
    exp.add_argument("file", help="path to .sgp file (read-only)")
    exp.add_argument("--out", default=None, help="output JSON path (default: stdout)")
    exp.add_argument("--local", action="store_true",
                     help="include edit history, all items (back/temporary) and answers (local only)")
    exp.add_argument("--indent", type=int, default=2, help="JSON indent (default 2)")
    exp.set_defaults(func=cmd_export)

    ver = sub.add_parser("verify", help="read-only check of an .sgp file and report truncatable tail")
    ver.add_argument("file", help="path to .sgp file (read-only)")
    ver.set_defaults(func=cmd_verify)
    return parser


def main(argv: Optional[Sequence[str]] = None) -> int:
    parser = _build_parser()
    args = parser.parse_args(argv)
    out = sys.stdout
    err = sys.stderr
    if hasattr(out, "reconfigure"):
        try:
            out.reconfigure(encoding="utf-8")
        except (ValueError, OSError):
            pass
    if hasattr(err, "reconfigure"):
        try:
            err.reconfigure(encoding="utf-8")
        except (ValueError, OSError):
            pass
    return int(args.func(args))


if __name__ == "__main__":  # pragma: no cover
    raise SystemExit(main())
