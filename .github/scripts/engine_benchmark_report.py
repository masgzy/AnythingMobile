#!/usr/bin/env python3
"""Collect one EngineBenchmarkCi raw-logcat report using only the stdlib."""

import argparse
from dataclasses import dataclass, replace
import os
from pathlib import Path
import re
import sys
from typing import Mapping, Optional, Sequence, Tuple


BEGIN_MARKER = "AM_ENGINE_BENCHMARK_BEGIN"
END_MARKER = "AM_ENGINE_BENCHMARK_END"
END_PATTERN = re.compile(
    r"AM_ENGINE_BENCHMARK_END completed=(true|false) cleaned=(true|false)"
)
MAX_LOG_BYTES = 1024 * 1024
CONTEXT_NOTE = (
    "Android x86_64模拟器/Debug包，不代表真机；只记录趋势不设耗时阈值"
)


@dataclass(frozen=True)
class BenchmarkReport:
    body: str
    completed: Optional[bool]
    cleaned: Optional[bool]
    errors: Tuple[str, ...]

    @property
    def success(self) -> bool:
        return not self.errors and self.completed is True and self.cleaned is True


def parse_report(log_text: str) -> BenchmarkReport:
    """Validate a unique, ordered marker pair; keep available body on failure.

    Raw logcat headers and other lines outside the pair are ignored. CRLF/CR
    line endings are normalized, but body content and spacing are retained.
    """
    lines = log_text.replace("\r\n", "\n").replace("\r", "\n").splitlines(True)
    values = [line[:-1] if line.endswith("\n") else line for line in lines]
    begins = [index for index, line in enumerate(values) if line == BEGIN_MARKER]
    begin_candidates = [
        index for index, line in enumerate(values) if line.startswith(BEGIN_MARKER)
    ]
    ends = [
        index for index, line in enumerate(values) if line.startswith(END_MARKER)
    ]
    errors = []
    if len(begins) != 1:
        errors.append("Expected exactly one BEGIN marker; found {}.".format(len(begins)))
    if len(begin_candidates) != len(begins):
        errors.append("Malformed BEGIN marker (the marker must be an exact line).")
    if len(ends) != 1:
        errors.append("Expected exactly one END marker; found {}.".format(len(ends)))

    completed = None
    cleaned = None
    for index in ends:
        match = END_PATTERN.fullmatch(values[index])
        if match is None:
            errors.append("Malformed END marker at line {}.".format(index + 1))
        elif len(ends) == 1:
            completed = match.group(1) == "true"
            cleaned = match.group(2) == "true"

    if begins and ends and min(ends) <= max(begins):
        errors.append("Markers are out of order (END must follow the only BEGIN).")

    body = ""
    if begins:
        start = begins[0]
        following_ends = [index for index in ends if index > start]
        stop = following_ends[0] if following_ends else len(lines)
        body = "".join(lines[start + 1 : stop])
    if not body.strip():
        errors.append("Benchmark report body is empty or unavailable.")
    if completed is False:
        errors.append("Benchmark did not complete: completed=false.")
    if cleaned is False:
        errors.append("Benchmark cleanup did not complete: cleaned=false.")
    return BenchmarkReport(body, completed, cleaned, tuple(errors))


def render_report(
    report: BenchmarkReport, metadata: Optional[Mapping[str, str]] = None
) -> str:
    """Render UTF-8-ready plain text, exposing only allowlisted CI metadata."""

    def flag(value: Optional[bool]) -> str:
        return "unknown" if value is None else str(value).lower()

    lines = [
        "Android Actions Engine Benchmark",
        "Result: {}".format("PASS" if report.success else "FAIL"),
        "completed={} cleaned={}".format(flag(report.completed), flag(report.cleaned)),
        CONTEXT_NOTE,
    ]
    for key in ("GITHUB_SHA", "GITHUB_RUN_ID"):
        if metadata and metadata.get(key):
            # Keep metadata single-line and bounded, even in an unusual CI environment.
            value = str(metadata[key]).replace("\r", " ").replace("\n", " ")[:256]
            lines.append("{}: {}".format(key, value))
    lines.append("")
    if report.errors:
        lines.append("Diagnostics:")
        lines.extend("- " + error for error in report.errors)
        lines.append("")
    lines.append("Benchmark report (available body):")
    prefix = "\n".join(lines) + "\n"
    body = report.body or "(no report body available)\n"
    return prefix + body + ("" if body.endswith("\n") else "\n")


def summary_markdown(report_text: str) -> str:
    """Fence arbitrary report text without allowing embedded backticks to escape."""
    longest = max((len(run) for run in re.findall(r"`+", report_text)), default=0)
    fence = "`" * max(3, longest + 1)
    return "\n## Android engine benchmark\n\n{}text\n{}\n{}\n".format(
        fence, report_text.rstrip("\n"), fence
    )


def read_report(log_path: Path) -> BenchmarkReport:
    """Read at most 1 MiB plus one byte, detecting size and UTF-8 failures."""
    try:
        with log_path.open("rb") as source:
            data = source.read(MAX_LOG_BYTES + 1)
    except OSError as error:
        return BenchmarkReport(
            "", None, None, ("Cannot read log file: {}.".format(error),)
        )
    errors = []
    if len(data) > MAX_LOG_BYTES:
        errors.append(
            "Input exceeds {} byte limit; log was truncated.".format(MAX_LOG_BYTES)
        )
        data = data[:MAX_LOG_BYTES]
    try:
        text = data.decode("utf-8")
    except UnicodeDecodeError:
        errors.append("Input is not valid UTF-8; undecodable bytes were replaced.")
        text = data.decode("utf-8", errors="replace")
    report = parse_report(text)
    return replace(report, errors=tuple(errors) + report.errors)


def main(
    argv: Optional[Sequence[str]] = None,
    environ: Optional[Mapping[str, str]] = None,
) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--log", required=True, type=Path, help="Raw filtered logcat file")
    parser.add_argument("--output", required=True, type=Path, help="UTF-8 plain-text report")
    arguments = parser.parse_args(argv)
    environment = os.environ if environ is None else environ
    report = read_report(arguments.log)
    text = render_report(report, environment)
    failed = not report.success
    try:
        arguments.output.parent.mkdir(parents=True, exist_ok=True)
        with arguments.output.open("w", encoding="utf-8", newline="\n") as output:
            output.write(text)
    except OSError as error:
        print("Cannot write benchmark output: {}".format(error), file=sys.stderr)
        failed = True

    summary_path = environment.get("GITHUB_STEP_SUMMARY")
    if summary_path:
        try:
            with Path(summary_path).open("a", encoding="utf-8", newline="\n") as summary:
                summary.write(summary_markdown(text))
        except OSError as error:
            print("Cannot append GitHub step summary: {}".format(error), file=sys.stderr)
            failed = True
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
