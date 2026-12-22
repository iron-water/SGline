"""Finding/Report model and the shared spec-level checks."""

from __future__ import annotations

import json
from dataclasses import dataclass, field
from typing import Any, Dict, List

from .replay import history_stats, replay, scene_stats
from .wire import Log, encode_edit

FAIL = "fail"
WARN = "warn"
INFO = "info"

REPORT_FORMAT = "sgp-checks/1"


@dataclass(frozen=True)
class Finding:
    severity: str
    code: str
    message: str


@dataclass
class Report:
    name: str
    findings: List[Finding] = field(default_factory=list)
    facts: Dict[str, Any] = field(default_factory=dict)
    status: str = "checked"  # checked | missing | format_error

    # -- recording ---------------------------------------------------------
    def fail(self, code: str, message: str) -> None:
        self.findings.append(Finding(FAIL, code, message))

    def warn(self, code: str, message: str) -> None:
        self.findings.append(Finding(WARN, code, message))

    def info(self, code: str, message: str) -> None:
        self.findings.append(Finding(INFO, code, message))

    def check(self, condition: bool, code: str, failure: str) -> bool:
        if not condition:
            self.fail(code, failure)
        return bool(condition)

    def soft(self, condition: bool, code: str, warning: str) -> bool:
        if not condition:
            self.warn(code, warning)
        return bool(condition)

    # -- results -----------------------------------------------------------
    @property
    def failures(self) -> List[Finding]:
        return [f for f in self.findings if f.severity == FAIL]

    @property
    def warnings(self) -> List[Finding]:
        return [f for f in self.findings if f.severity == WARN]

    @property
    def ok(self) -> bool:
        return self.status == "checked" and not self.failures

    def counts(self) -> Dict[str, int]:
        return {
            "fail": len(self.failures),
            "warn": len(self.warnings),
            "info": sum(1 for f in self.findings if f.severity == INFO),
        }

    def to_dict(self) -> Dict[str, Any]:
        return {
            "format": REPORT_FORMAT,
            "name": self.name,
            "status": self.status,
            "ok": self.ok,
            "counts": self.counts(),
            "facts": self.facts,
            "findings": [
                {"severity": f.severity, "code": f.code, "message": f.message} for f in self.findings
            ],
        }


def check_spec(
    report: Report,
    log: Log,
    *,
    require_no_tail: bool = False,
    require_unique_frames: bool = False,
) -> None:
    """Checks every well-formed SGP file must satisfy, straight from FORMAT.md."""
    frames = log.frames
    # Contiguous frame layout: first frame starts right after the signature and
    # each next frame starts where the previous ended; good_bytes is the end.
    if frames:
        expected = 8
        contiguous = True
        for frame in frames:
            if frame.offset != expected:
                contiguous = False
                break
            expected = frame.end
        report.check(
            contiguous,
            "spec.frames_contiguous",
            "frame offsets do not tile the file from byte 8 without gaps or overlaps",
        )
        report.check(
            log.good_bytes == expected,
            "spec.good_bytes",
            f"good_bytes {log.good_bytes} != end of last complete frame {expected}",
        )
    else:
        report.check(
            log.good_bytes in (0, 8),
            "spec.good_bytes",
            f"good_bytes {log.good_bytes} with no frames (expected 0 or 8)",
        )

    # A strict signature prefix is an interrupted first write: empty page + tail.
    if log.status == "signature_prefix":
        report.warn("spec.signature_prefix", f"{log.size} byte(s) are a strict prefix of the SGP1 signature")
    if log.tail is not None and log.status != "signature_prefix":
        message = f"truncatable tail: {log.tail.bytes} byte(s) at offset {log.tail.offset} ({log.tail.reason})"
        if require_no_tail:
            report.fail("spec.no_tail", message)
        else:
            report.warn("spec.tail", message)

    # Canonical re-encode: decoding then encoding must reproduce the payload
    # bytes, which proves the decoder consumed every field and that varuint /
    # bool / string encodings are minimal and exact.
    for frame in frames:
        try:
            again = encode_edit(frame.edit)
        except Exception as exc:  # noqa: BLE001 - report, never crash the check
            report.fail("spec.reencode", f"frame {frame.index} cannot be re-encoded: {exc}")
            continue
        if again != frame.payload:
            report.fail(
                "spec.reencode",
                f"frame {frame.index} payload is not canonically encoded "
                f"(re-encoded {len(again)} bytes vs {len(frame.payload)})",
            )

    # Frame uniqueness: no two frames may carry the same payload or CRC.
    payloads = [f.payload_sha256 for f in frames]
    crcs = [f.crc for f in frames]
    duplicates = len(payloads) - len(set(payloads))
    crc_duplicates = len(crcs) - len(set(crcs))
    if duplicates or crc_duplicates:
        message = f"{duplicates} duplicate payload(s), {crc_duplicates} duplicate CRC(s) across {len(frames)} frames"
        if require_unique_frames:
            report.fail("spec.frames_unique", message)
        else:
            report.warn("spec.frames_unique", message)

    times = [f.edit.time for f in frames]
    if any(b < a for a, b in zip(times, times[1:])):
        report.warn("spec.time_order", "Edit.time goes backwards across frames")


def verify_facts(log: Log) -> Dict[str, Any]:
    """Numbers mirroring ``sgp-verify/1`` so the two tools can be compared field by field."""
    page = replay(log)
    facts: Dict[str, Any] = {
        "status": log.status,
        "bytes": log.size,
        "good_bytes": log.good_bytes,
        "tail_bytes": log.tail.bytes if log.tail is not None else 0,
        "sha256": log.sha256,
        "frames": len(log.frames),
        "history": history_stats(log),
        "scene": scene_stats(page),
    }
    if log.tail is not None:
        facts["tail"] = {"offset": log.tail.offset, "bytes": log.tail.bytes, "reason": log.tail.reason}
    return facts


def dumps(document: Any) -> str:
    return json.dumps(document, ensure_ascii=False, indent=2, allow_nan=False) + "\n"
