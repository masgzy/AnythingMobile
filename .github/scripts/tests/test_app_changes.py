"""Stdlib tests: python3 -B -m unittest discover -s .github/scripts/tests -p test_app_changes.py."""
from contextlib import redirect_stdout
import importlib.util
import io
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest import mock


SCRIPT = Path(__file__).resolve().parents[1] / "app_changes.py"
SPEC = importlib.util.spec_from_file_location("app_changes", SCRIPT)
gate = importlib.util.module_from_spec(SPEC)
sys.modules[SPEC.name] = gate
SPEC.loader.exec_module(gate)


def push(base, head):
    return {"before": base, "after": head}


def pr(base, head):
    return {"pull_request": {"base": {"sha": base}, "head": {"sha": head}}}


class PathTests(unittest.TestCase):
    def test_effective_inputs(self):
        for path in (
            "app/src/main/Example.kt", "app/src/test/ExampleTest.kt", "app/build.gradle.kts",
            "engine/src/lib.rs", "engine/build-so.sh", "engine/vendor/a/src/lib.rs",
            "engine/data/data.bin", "engine/.cargo/config.toml", "engine/tests/check.rs",
            "gradle/wrapper/gradle-wrapper.jar", "gradle/libs.versions.toml",
            "build.gradle.kts", "settings.gradle.kts", "gradle.properties", "gradlew", "gradlew.bat",
            "buildSrc/src/main/kotlin/plugin.kt", "build-logic/conventions/build.gradle.kts",
            "dependencies.gradle.kts", "gradlew-custom",
            "Cargo.toml", "Cargo.lock", ".cargo/config", ".cargo/config.toml",
            ".cargo/extra-config.toml", ".cargo/target-spec.json",
            "rust-toolchain", "rust-toolchain.toml", "rust-toolchain-nightly",
            "app", "engine", "gradle", "buildSrc", "build-logic", ".cargo",
            "app/a\nb\tc.kt", "app/中文.kt",
        ):
            with self.subTest(path=path):
                self.assertTrue(gate.is_app_input(path))

    def test_maintenance_is_not_app_input(self):
        for path in (
            "README.md", "CHANGELOG.md", "docs/guide.md", "website/app/page.tsx", "website-preview.html",
            ".github/workflows/ci.yml", ".github/actions/app-changes/action.yml",
            ".github/actions/rust-libs/action.yml", ".github/scripts/app_changes.py",
            ".github/scripts/tests/test_app_changes.py", ".gitignore",
            "app-notes/file", "application/file", "engine-notes/file", "gradle.md",
            "buildSrc-notes/plugin.kt", "build-logic-notes/file", "docs/dependencies.gradle.kts",
            "docs/Cargo.toml", "docs/rust-toolchain.toml", "rustfmt.toml", "clippy.toml",
        ):
            with self.subTest(path=path):
                self.assertFalse(gate.is_app_input(path))

    def test_commit_sha_rejects_options_revs_zero_and_malformed_values(self):
        for value in (None, 42, "", "0" * 40, "0" * 64, "--help", "HEAD", "a" * 39,
                      "a" * 41, "a" * 40 + "\n", "z" * 40, "a" * 40 + "^{commit}"):
            with self.subTest(value=value):
                with self.assertRaises(gate.ComparisonUnavailable):
                    gate.commit_sha(value)
        self.assertEqual("a" * 40, gate.commit_sha("A" * 40))
        self.assertEqual("a" * 64, gate.commit_sha("a" * 64))


class RepositoryTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.repo = self.root / "repo"
        self.repo.mkdir()
        self.git("init", "--initial-branch=main")
        self.git("config", "user.name", "Gate Test")
        self.git("config", "user.email", "gate@example.invalid")
        self.write("README.md", "base\n")
        self.write("app/source.kt", "base app\n")
        self.base = self.commit()

    def git(self, *args, repo=None):
        result = subprocess.run(
            ["git", "-C", str(repo or self.repo), *args], check=True,
            stdout=subprocess.PIPE, stderr=subprocess.PIPE,
            env={**os.environ, "GIT_CONFIG_NOSYSTEM": "1", "GIT_CONFIG_GLOBAL": os.devnull,
                 "GIT_AUTHOR_DATE": "2026-01-01T00:00:00Z", "GIT_COMMITTER_DATE": "2026-01-01T00:00:00Z"},
        )
        return result.stdout.decode().strip()

    def write(self, name, content="content\n"):
        target = self.repo / name
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text(content)

    def commit(self):
        self.git("add", "--all")
        self.git("commit", "--quiet", "-m", "test commit")
        return self.git("rev-parse", "HEAD")

    def decision(self, name, event, repo=None):
        return gate.evaluate(name, event, repo or self.repo).changed

    def test_push_maintenance_only_skips(self):
        self.write("docs/page.md")
        self.write("website/page.tsx")
        self.write(".github/workflows/ci.yml")
        self.assertFalse(self.decision("push", push(self.base, self.commit())))

    def test_push_app_input_builds(self):
        self.write("app/source.kt", "changed app\n")
        self.assertTrue(self.decision("push", push(self.base, self.commit())))

    def test_empty_comparison_skips(self):
        self.assertFalse(self.decision("push", push(self.base, self.base)))

    def test_push_is_two_dot_not_merge_base(self):
        self.git("checkout", "-b", "old")
        self.write("app/source.kt", "changed app\n")
        before = self.commit()
        self.git("checkout", "main")
        self.write("docs/page.md")
        after = self.commit()
        # Force push replaces an application tree even though the new branch's
        # changes since its merge base are docs-only.
        self.assertTrue(self.decision("push", push(before, after)))

    def test_delete_app_input_builds(self):
        (self.repo / "app/source.kt").unlink()
        self.assertTrue(self.decision("push", push(self.base, self.commit())))

    def test_rename_out_of_app_builds(self):
        self.git("mv", "app/source.kt", "source.txt")
        self.assertTrue(self.decision("push", push(self.base, self.commit())))

    def test_rename_into_app_builds(self):
        self.git("mv", "README.md", "app/readme.md")
        self.assertTrue(self.decision("push", push(self.base, self.commit())))

    def test_rename_maintenance_skips(self):
        self.git("mv", "README.md", "docs.md")
        self.assertFalse(self.decision("push", push(self.base, self.commit())))

    def test_nul_delimited_names_and_non_utf8(self):
        self.write("app/new\nline\tname.kt")
        raw_path = os.fsencode(self.repo) + b"/app/non-utf8-\xff.kt"
        with open(raw_path, "wb") as stream:
            stream.write(b"data")
        head = self.commit()
        paths = gate.changed_paths(self.repo, self.base, head)
        self.assertIn("app/new\nline\tname.kt", paths)
        self.assertIn(os.fsdecode(b"app/non-utf8-\xff.kt"), paths)
        self.assertTrue(self.decision("push", push(self.base, head)))

    def test_pr_ignores_base_branch_changes(self):
        self.git("checkout", "-b", "feature")
        self.write("docs/page.md")
        head = self.commit()
        self.git("checkout", "main")
        self.write("app/source.kt", "base branch change\n")
        base = self.commit()
        self.assertFalse(self.decision("pull_request", pr(base, head)))

    def test_pr_detects_head_changes_even_if_base_has_same_tree(self):
        self.git("checkout", "-b", "feature")
        self.write("app/source.kt", "same application change\n")
        head = self.commit()
        self.git("checkout", "main")
        self.write("app/source.kt", "same application change\n")
        self.write("docs/base.md")
        base = self.commit()
        self.assertTrue(self.decision("pull_request", pr(base, head)))

    def test_pr_uses_event_head_not_checkout_merge_tree(self):
        self.git("checkout", "-b", "feature")
        self.write("docs/page.md")
        head = self.commit()
        self.git("checkout", "main")
        self.write("app/base.kt")
        base = self.commit()
        self.git("merge", "--no-edit", "feature")
        self.assertFalse(self.decision("pull_request", pr(base, head)))

    def test_missing_and_zero_commits_fail_open(self):
        for base, head in (("0" * 40, self.base), ("f" * 40, self.base),
                           (self.base, "0" * 40), (self.base, "f" * 40)):
            with self.subTest(base=base, head=head):
                self.assertTrue(self.decision("push", push(base, head)))
                self.assertTrue(self.decision("pull_request", pr(base, head)))

    def test_non_commit_object_fails_open(self):
        tree = self.git("rev-parse", "HEAD^{tree}")
        self.assertTrue(self.decision("push", push(tree, self.base)))

    def test_unrelated_pr_histories_fail_open(self):
        self.git("checkout", "--orphan", "unrelated")
        self.git("rm", "-rf", ".")
        self.write("docs/only.md")
        head = self.commit()
        self.assertTrue(self.decision("pull_request", pr(self.base, head)))

    def test_shallow_push_missing_base_fails_open(self):
        self.write("docs/page.md")
        head = self.commit()
        shallow = self.root / "shallow"
        self.git("clone", "--quiet", "--depth=1", self.repo.as_uri(), str(shallow))
        self.assertTrue(self.decision("push", push(self.base, head), repo=shallow))

    def test_shallow_push_with_both_trees_can_skip(self):
        self.write("docs/page.md")
        head = self.commit()
        shallow = self.root / "shallow"
        self.git("clone", "--quiet", "--depth=2", self.repo.as_uri(), str(shallow))
        self.assertEqual("true", self.git("rev-parse", "--is-shallow-repository", repo=shallow))
        self.assertFalse(self.decision("push", push(self.base, head), repo=shallow))

    def test_shallow_pr_fails_open_even_with_apparent_merge_base(self):
        self.write("docs/page.md")
        head = self.commit()
        shallow = self.root / "shallow"
        self.git("clone", "--quiet", "--depth=2", self.repo.as_uri(), str(shallow))
        self.assertTrue(self.decision("pull_request", pr(self.base, head), repo=shallow))

    def test_diff_never_runs_configured_external_diff_textconv_or_fsmonitor(self):
        marker = self.root / "helper-was-run"
        helper = self.root / "untrusted-helper.sh"
        helper.write_text(f"#!/bin/sh\ntouch '{marker}'\nexit 1\n")
        helper.chmod(0o755)
        self.write(".gitattributes", "* diff=untrusted\n")
        self.write("app/source.kt", "changed\n")
        head = self.commit()
        self.git("config", "diff.external", str(helper))
        self.git("config", "diff.untrusted.command", str(helper))
        self.git("config", "diff.untrusted.textconv", str(helper))
        self.git("config", "core.fsmonitor", str(helper))
        with mock.patch.dict(os.environ, {"GIT_EXTERNAL_DIFF": str(helper)}):
            self.assertIn("app/source.kt", gate.changed_paths(self.repo, self.base, head))
            self.assertTrue(self.decision("push", push(self.base, head)))
        self.assertFalse(marker.exists(), "Git must not execute repository-configured helpers")


class FailureAndCliTests(unittest.TestCase):
    def test_manual_dispatch_needs_no_event_or_git(self):
        with mock.patch.object(gate, "git", side_effect=AssertionError("git must not run")):
            self.assertTrue(gate.evaluate("workflow_dispatch", None, Path("/missing")).changed)

    def test_invalid_event_shapes_and_unsupported_events_fail_open(self):
        for name, event in (
            ("push", None), ("push", []), ("push", {}), ("push", {"before": "--help"}),
            ("pull_request", {}), ("pull_request", {"pull_request": []}),
            ("pull_request", {"pull_request": {"base": [], "head": {}}}),
            ("pull_request_target", {}), ("schedule", {}), ("", {}),
        ):
            with self.subTest(name=name, event=event):
                self.assertTrue(gate.evaluate(name, event, Path(".")).changed)

    def test_git_failures_and_timeout_fail_open(self):
        failures = (OSError("missing Git"), subprocess.TimeoutExpired("git", 20),
                    subprocess.CalledProcessError(1, "git"))
        for failure in failures:
            with self.subTest(failure=failure), mock.patch.object(gate, "git", side_effect=failure):
                self.assertTrue(gate.evaluate("push", push("a" * 40, "b" * 40), Path(".")).changed)

    def test_ambiguous_pr_merge_bases_fail_open(self):
        with mock.patch.object(gate, "git", side_effect=[b"commit\n", b"commit\n", b"false\n",
                                                        b"a" * 40 + b"\n" + b"b" * 40 + b"\n"]):
            self.assertTrue(gate.evaluate("pull_request", pr("a" * 40, "b" * 40), Path(".")).changed)

    def test_malformed_diff_output_fails_open(self):
        with mock.patch.object(gate, "git", side_effect=[b"commit\n", b"commit\n", b"docs/file"]):
            self.assertTrue(gate.evaluate("push", push("a" * 40, "b" * 40), Path(".")).changed)

    def run_main(self, env, *args):
        with mock.patch.dict(os.environ, env, clear=True), redirect_stdout(io.StringIO()) as stdout:
            status = gate.main(list(args))
        self.assertEqual(0, status)
        return stdout.getvalue()

    def test_cli_manual_always_writes_true_without_event(self):
        with tempfile.TemporaryDirectory() as root:
            output = Path(root) / "output"
            output.write_text("prior=value\n")
            self.run_main({"GITHUB_EVENT_NAME": "workflow_dispatch", "GITHUB_OUTPUT": str(output)})
            self.assertEqual("prior=value\nchanged=true\n", output.read_text())

    def test_cli_bad_or_missing_json_writes_true(self):
        with tempfile.TemporaryDirectory() as root:
            event = Path(root) / "event.json"
            output = Path(root) / "output"
            for body in (None, "not JSON", "[]", '{"before": 123}', "\ufeff{}"):
                with self.subTest(body=body):
                    if body is not None:
                        event.write_text(body)
                    self.run_main({"GITHUB_EVENT_NAME": "push", "GITHUB_EVENT_PATH": str(event),
                                   "GITHUB_OUTPUT": str(output)})
                    self.assertTrue(output.read_text().endswith("changed=true\n"))

    def test_cli_outputs_false_on_successful_comparison(self):
        with tempfile.TemporaryDirectory() as root:
            event = Path(root) / "event.json"
            output = Path(root) / "output"
            event.write_text(json.dumps(push("a" * 40, "b" * 40)))
            with mock.patch.object(gate, "evaluate", return_value=gate.Decision(False, "no inputs")) as evaluate:
                self.run_main({"GITHUB_EVENT_NAME": "push", "GITHUB_EVENT_PATH": str(event),
                               "GITHUB_OUTPUT": str(output), "GITHUB_WORKSPACE": root})
            self.assertEqual("changed=false\n", output.read_text())
            self.assertEqual(Path(root), evaluate.call_args.args[2])

    def test_cli_output_write_failure_is_not_silently_successful(self):
        with tempfile.TemporaryDirectory() as root:
            with self.assertRaises(OSError):
                self.run_main({"GITHUB_EVENT_NAME": "workflow_dispatch", "GITHUB_OUTPUT": root})


if __name__ == "__main__":
    unittest.main()
