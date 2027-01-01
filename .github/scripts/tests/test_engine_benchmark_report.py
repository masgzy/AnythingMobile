"""Standard-library tests; run with unittest discovery from the repository root."""

from contextlib import redirect_stderr
import importlib.util
import io
from pathlib import Path
import sys
import tempfile
import unittest


SCRIPT = Path(__file__).resolve().parents[1] / "engine_benchmark_report.py"
SPEC = importlib.util.spec_from_file_location("engine_benchmark_report", SCRIPT)
benchmark = importlib.util.module_from_spec(SPEC)
sys.modules[SPEC.name] = benchmark
SPEC.loader.exec_module(benchmark)

BEGIN = benchmark.BEGIN_MARKER
END = benchmark.END_MARKER


def log(body="scan_ms=12\n", completed="true", cleaned="true"):
    return "{}\n{}{} completed={} cleaned={}\n".format(
        BEGIN, body, END, completed, cleaned
    )


class ParseReportTests(unittest.TestCase):
    def test_success_preserves_body_spacing_and_unicode(self):
        body = "扫描耗时=12\n  details: p95=4 ms  \n\n"
        report = benchmark.parse_report(log(body))
        self.assertTrue(report.success)
        self.assertEqual(body, report.body)
        self.assertTrue(report.completed)
        self.assertTrue(report.cleaned)
        self.assertEqual((), report.errors)

    def test_partial_result_flags_are_failures(self):
        for completed, cleaned in (("false", "true"), ("true", "false"), ("false", "false")):
            with self.subTest(completed=completed, cleaned=cleaned):
                report = benchmark.parse_report(log(completed=completed, cleaned=cleaned))
                self.assertFalse(report.success)
                self.assertEqual("scan_ms=12\n", report.body)
                self.assertIn("false", " ".join(report.errors))

    def test_missing_end_keeps_partial_body(self):
        report = benchmark.parse_report(BEGIN + "\nscan_ms=12\nunfinished")
        self.assertFalse(report.success)
        self.assertEqual("scan_ms=12\nunfinished", report.body)
        self.assertIn("END marker; found 0", " ".join(report.errors))

    def test_missing_begin_is_failure(self):
        report = benchmark.parse_report("scan_ms=12\n" + END + " completed=true cleaned=true\n")
        self.assertFalse(report.success)
        self.assertIn("BEGIN marker; found 0", " ".join(report.errors))

    def test_duplicate_complete_runs_fail(self):
        report = benchmark.parse_report(log() + log("second=3\n"))
        self.assertFalse(report.success)
        self.assertIn("BEGIN marker; found 2", " ".join(report.errors))
        self.assertIn("END marker; found 2", " ".join(report.errors))

    def test_duplicate_individual_markers_fail(self):
        for text in (BEGIN + "\n" + log(), log() + END + " completed=true cleaned=true\n"):
            with self.subTest(text=text):
                self.assertFalse(benchmark.parse_report(text).success)

    def test_extra_malformed_markers_fail_despite_one_valid_pair(self):
        for extra in (BEGIN + " extra\n", END + " extra\n"):
            for text in (extra + log(), log() + extra, log(extra + "body\n")):
                with self.subTest(text=text):
                    self.assertFalse(benchmark.parse_report(text).success)

    def test_end_before_begin_fails(self):
        report = benchmark.parse_report(END + " completed=true cleaned=true\n" + BEGIN + "\nbody\n")
        self.assertFalse(report.success)
        self.assertIn("out of order", " ".join(report.errors))

    def test_empty_or_whitespace_body_fails(self):
        for body in ("", "\n", " \t\n"):
            with self.subTest(body=body):
                report = benchmark.parse_report(log(body))
                self.assertFalse(report.success)
                self.assertIn("body is empty", " ".join(report.errors))

    def test_crlf_and_logcat_headers_are_supported(self):
        text = "--------- beginning of main\r\n" + log().replace("\n", "\r\n")
        text += "--------- beginning of system\r\n"
        report = benchmark.parse_report(text)
        self.assertTrue(report.success)
        self.assertEqual("scan_ms=12\n", report.body)

    def test_markers_are_exact_lines(self):
        variants = (
            log().replace(BEGIN, BEGIN + " extra"),
            log().replace(BEGIN, " " + BEGIN),
            log().replace("completed=true", "completed=TRUE"),
            log().replace("cleaned=true", "cleaned=true extra"),
            log().replace(" completed=true cleaned=true", " cleaned=true completed=true"),
        )
        for text in variants:
            with self.subTest(text=text):
                self.assertFalse(benchmark.parse_report(text).success)

    def test_empty_log_fails(self):
        report = benchmark.parse_report("")
        self.assertFalse(report.success)
        self.assertEqual(3, len(report.errors))

    def test_end_without_final_newline_succeeds(self):
        self.assertTrue(benchmark.parse_report(log().rstrip("\n")).success)

    def test_render_includes_caveat_status_and_only_allowed_metadata(self):
        text = benchmark.render_report(
            benchmark.parse_report(log()),
            {"GITHUB_SHA": "abc123", "GITHUB_RUN_ID": "456", "SECRET_TOKEN": "hidden"},
        )
        self.assertIn("Result: PASS", text)
        self.assertIn(benchmark.CONTEXT_NOTE, text)
        self.assertIn("GITHUB_SHA: abc123", text)
        self.assertIn("GITHUB_RUN_ID: 456", text)
        self.assertNotIn("SECRET", text)
        self.assertNotIn("hidden", text)

    def test_metadata_is_bounded_and_single_line(self):
        text = benchmark.render_report(
            benchmark.parse_report(log()),
            {"GITHUB_SHA": "abc\r\nnext", "GITHUB_RUN_ID": "x" * 1000},
        )
        self.assertIn("GITHUB_SHA: abc  next\n", text)
        self.assertIn("GITHUB_RUN_ID: " + "x" * 256 + "\n", text)
        self.assertNotIn("x" * 257, text)


class MainTests(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name)
        self.source = self.root / "logcat.txt"
        self.output = self.root / "artifacts" / "report.txt"

    def run_main(self, text=None, environ=None):
        if text is not None:
            self.source.write_text(text, encoding="utf-8")
        return benchmark.main(
            ["--log", str(self.source), "--output", str(self.output)],
            {} if environ is None else environ,
        )

    def test_success_creates_utf8_output_and_parent(self):
        self.assertEqual(0, self.run_main(log("测试=12\n")))
        text = self.output.read_text(encoding="utf-8")
        self.assertIn("Result: PASS", text)
        self.assertIn("测试=12", text)
        self.assertIn(benchmark.CONTEXT_NOTE, text)

    def test_partial_result_writes_diagnostic_output(self):
        self.assertNotEqual(0, self.run_main(log(completed="false")))
        text = self.output.read_text(encoding="utf-8")
        self.assertIn("Result: FAIL", text)
        self.assertIn("completed=false cleaned=true", text)
        self.assertIn("scan_ms=12", text)

    def test_missing_log_still_creates_failure_output(self):
        self.assertNotEqual(0, self.run_main())
        text = self.output.read_text(encoding="utf-8")
        self.assertIn("Result: FAIL", text)
        self.assertIn("Cannot read log file", text)

    def test_empty_file_creates_failure_output(self):
        self.assertNotEqual(0, self.run_main(""))
        self.assertIn("body is empty", self.output.read_text(encoding="utf-8"))

    def test_invalid_protocol_always_writes_output_and_appends_summary(self):
        variants = (
            BEGIN + "\n" + log(),
            log() + log(),
            log() + END + "\n",
            log().replace(BEGIN, BEGIN + " extra"),
            log().replace(END + " completed=true cleaned=true\n", ""),
            END + " completed=true cleaned=true\n" + BEGIN + "\nbody\n",
            log(""),
            log(cleaned="false"),
        )
        summary = self.root / "summary.md"
        for index, text in enumerate(variants, 1):
            with self.subTest(text=text):
                self.assertNotEqual(
                    0, self.run_main(text, {"GITHUB_STEP_SUMMARY": str(summary)})
                )
                output = self.output.read_text(encoding="utf-8")
                self.assertIn("Result: FAIL", output)
                self.assertIn("Diagnostics:", output)
                self.assertEqual(
                    index, summary.read_text(encoding="utf-8").count("Result: FAIL")
                )

    def test_unreadable_input_directory_writes_failure_output(self):
        self.source.mkdir()
        self.assertNotEqual(0, self.run_main())
        self.assertIn("Cannot read log file", self.output.read_text(encoding="utf-8"))

    def test_size_limit_rejects_even_complete_report_at_start(self):
        self.source.write_bytes(log().encode() + b"x" * benchmark.MAX_LOG_BYTES)
        self.assertNotEqual(0, self.run_main())
        text = self.output.read_text(encoding="utf-8")
        self.assertIn("Result: FAIL", text)
        self.assertIn("byte limit", text)
        self.assertIn("log was truncated", text)

    def test_exact_size_limit_is_accepted(self):
        raw = log().encode()
        self.source.write_bytes(b" " * (benchmark.MAX_LOG_BYTES - len(raw) - 1) + b"\n" + raw)
        self.assertEqual(0, self.run_main())

    def test_invalid_utf8_is_diagnosed_and_replaced(self):
        self.source.write_bytes(BEGIN.encode() + b"\nvalue=\xff\n" + END.encode() + b" completed=true cleaned=true\n")
        self.assertNotEqual(0, self.run_main())
        text = self.output.read_text(encoding="utf-8")
        self.assertIn("not valid UTF-8", text)
        self.assertIn("value=\ufffd", text)

    def test_summary_appends_with_backtick_safe_fence(self):
        summary = self.root / "summary.md"
        summary.write_text("Existing summary\n", encoding="utf-8")
        env = {"GITHUB_STEP_SUMMARY": str(summary), "GITHUB_SHA": "abc123", "SECRET": "hidden"}
        self.assertEqual(0, self.run_main(log("```\n`````injection\n测量=9\n"), env))
        text = summary.read_text(encoding="utf-8")
        self.assertTrue(text.startswith("Existing summary\n"))
        self.assertIn("\n``````text\n", text)
        self.assertTrue(text.endswith("\n``````\n"))
        self.assertIn(self.output.read_text(encoding="utf-8").rstrip("\n"), text)
        self.assertNotIn("hidden", text)
        self.assertEqual(0, self.run_main(log(), env))
        self.assertEqual(2, summary.read_text(encoding="utf-8").count("## Android engine benchmark"))

    def test_missing_log_also_appends_failure_summary(self):
        summary = self.root / "summary.md"
        self.assertNotEqual(0, self.run_main(environ={"GITHUB_STEP_SUMMARY": str(summary)}))
        self.assertIn("Cannot read log file", summary.read_text(encoding="utf-8"))

    def test_summary_write_failure_returns_nonzero_but_keeps_output(self):
        with redirect_stderr(io.StringIO()) as stderr:
            code = self.run_main(log(), {"GITHUB_STEP_SUMMARY": str(self.root)})
        self.assertNotEqual(0, code)
        self.assertIn("Cannot append GitHub step summary", stderr.getvalue())
        self.assertIn("Result: PASS", self.output.read_text(encoding="utf-8"))

    def test_output_write_failure_is_reported(self):
        self.output.parent.mkdir()
        self.output.mkdir()
        with redirect_stderr(io.StringIO()) as stderr:
            code = self.run_main(log())
        self.assertNotEqual(0, code)
        self.assertIn("Cannot write benchmark output", stderr.getvalue())


if __name__ == "__main__":
    unittest.main()
