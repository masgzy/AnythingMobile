"""Regression checks for the native/Gradle cache and no-APK maintenance gate."""
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
import unittest


ROOT = Path(__file__).resolve().parents[3]


def text(path):
    return (ROOT / path).read_text(encoding="utf-8")


def trigger_paths(workflow, event):
    # These workflow sections deliberately use explicit lists (no YAML aliases).
    section = re.search(rf"^  {event}:\n(.*?)(?=^  \w|^\S)", workflow, re.M | re.S)
    if section is None:
        raise AssertionError(f"missing {event} section")
    return re.findall(r"^      - ['\"](.+)['\"]$", section[1], re.M)


class WiringTests(unittest.TestCase):
    def test_push_and_pr_share_complete_application_filters(self):
        expected = {
            "app/**", "engine/**", "gradle/**", "buildSrc/**", "build-logic/**",
            "*.gradle.kts", "gradle.properties", "gradlew*", ".cargo/**",
            "Cargo.toml", "Cargo.lock", "rust-toolchain*", ".github/**",
            "!.github/workflows/website.yml",
        }
        for name in ("ci", "emulator"):
            workflow = text(f".github/workflows/{name}.yml")
            for event in ("push", "pull_request"):
                with self.subTest(workflow=name, event=event):
                    self.assertEqual(set(trigger_paths(workflow, event)), expected)

    def test_both_expensive_jobs_require_the_application_gate(self):
        for name in ("ci", "emulator"):
            workflow = text(f".github/workflows/{name}.yml")
            self.assertIn("uses: ./.github/actions/app-changes", workflow)
            self.assertIn("fetch-depth: 0", workflow)
            self.assertIn("needs: changes\n    if: needs.changes.outputs.application == 'true'", workflow)
            self.assertIn("application: ${{ steps.changes.outputs.changed }}", workflow)

    def test_all_native_builds_use_the_same_verified_action(self):
        for name in ("ci", "emulator", "release"):
            workflow = text(f".github/workflows/{name}.yml")
            self.assertEqual(workflow.count("uses: ./.github/actions/rust-libs"), 1)
            self.assertNotRegex(workflow, r"(?m)^\s+(?:run: .*|\./)engine/build-so\.sh")
        release = text(".github/workflows/release.yml")
        self.assertNotIn("write-cache:", release)
        for name in ("ci", "emulator"):
            self.assertIn("write-cache: 'true'", text(f".github/workflows/{name}.yml"))

    def test_gradle_cache_is_shared_and_does_not_cache_project_outputs(self):
        for name in ("ci", "emulator", "release"):
            workflow = text(f".github/workflows/{name}.yml")
            self.assertEqual(workflow.count("uses: ./.github/actions/gradle-cache"), 1)
            self.assertNotIn("~/.gradle", workflow)
        action = text(".github/actions/gradle-cache/action.yml")
        self.assertIn("uses: gradle/actions/setup-gradle@v6", action)
        self.assertIn("github.event_name == 'pull_request' || github.ref != 'refs/heads/main'", action)
        self.assertNotRegex(action, r"(?m)^\s+(cache-encryption-key|gradle-home-cache-includes):")
        properties = text("gradle.properties")
        self.assertRegex(properties, r"(?m)^org.gradle.caching=true$")
        self.assertRegex(properties, r"(?m)^org.gradle.configuration-cache=false$")

    def test_native_cache_is_exact_and_uses_identical_restore_save_paths(self):
        action = text(".github/actions/rust-libs/action.yml")
        paths = re.findall(r"^        path: \|\n((?:          .+\n)+)", action, re.M)
        self.assertEqual(len(paths), 2)
        self.assertEqual(paths[0], paths[1])
        self.assertEqual(len(paths[0].splitlines()), 4)
        self.assertNotRegex(action, r"(?m)^\s+restore-keys:")
        self.assertIn("github.ref == 'refs/heads/main'", action)
        self.assertIn("inputs.write-cache == 'true'", action)
        self.assertIn("verify", action)

    @unittest.skipUnless(shutil.which("actionlint"), "actionlint is an optional local tool")
    def test_composite_steps_pass_workflow_schema_and_shell_lint(self):
        for name in ("app-changes", "gradle-cache", "rust-checks", "rust-libs"):
            action = text(f".github/actions/{name}/action.yml")
            steps = action.split("  steps:\n", 1)[1]
            wrapper = (
                "name: Composite lint\non:\n  workflow_dispatch:\n    inputs:\n"
                "      write-cache:\n        type: string\n"
                "jobs:\n  check:\n    runs-on: ubuntu-latest\n    steps:\n"
                + "\n".join("  " + line for line in steps.splitlines()) + "\n"
            )
            with tempfile.TemporaryDirectory() as directory:
                file = Path(directory) / "composite.yml"
                file.write_text(wrapper, encoding="utf-8")
                result = subprocess.run(["actionlint", "-color", str(file)], cwd=ROOT,
                                        text=True, capture_output=True)
                with self.subTest(action=name):
                    self.assertEqual(result.returncode, 0, result.stdout + result.stderr)


if __name__ == "__main__":
    unittest.main()
