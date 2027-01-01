#!/usr/bin/env python3
"""Lightweight, standard-library-only application build gate.

Call after checkout (fetch-depth: 0 is recommended). Push compares the event's
before/after trees; PR compares merge-base(base.sha, head.sha) to head.sha, never
the synthetic checkout merge commit. No fetch, token, build script, external diff,
or textconv is used. Incomplete/ambiguous history always means build, not skip.
"""
from __future__ import annotations

import argparse
from dataclasses import dataclass
import json
import os
from pathlib import Path
import re
import subprocess


ROOT_INPUTS = frozenset({
    "gradle.properties", "Cargo.toml", "Cargo.lock",
})
INPUT_DIRS = ("app", "engine", "gradle", "buildSrc", "build-logic", ".cargo")
SHA = re.compile(r"(?:[0-9a-fA-F]{40}|[0-9a-fA-F]{64})\Z")


@dataclass(frozen=True)
class Decision:
    changed: bool
    reason: str


class ComparisonUnavailable(ValueError):
    """We cannot prove that application inputs are unchanged."""


def is_app_input(path: str) -> bool:
    """Git tree paths, not filesystem paths; deleted inputs count too."""
    return (
        # A gitlink/symlink replacing an input directory is itself an input.
        any(path == directory or path.startswith(directory + "/") for directory in INPUT_DIRS)
        or path in ROOT_INPUTS
        or ("/" not in path and (
            path.startswith(("rust-toolchain", "gradlew")) or path.endswith(".gradle.kts")
        ))
    )


def git(repo: Path, *args: str) -> bytes:
    # Disable repository-configured fsmonitor/hooks as well as diff helpers.
    # argv (never a shell) and full validated object IDs prevent option injection.
    result = subprocess.run(
        ["git", "--no-pager", "--no-replace-objects", "-c", "core.fsmonitor=false",
         "-c", "core.hooksPath=/dev/null", "-c", "protocol.allow=never",
         "-C", os.fspath(repo), *args],
        stdout=subprocess.PIPE, stderr=subprocess.PIPE, check=True, timeout=20,
        # Do not turn missing objects in a partial clone into an implicit fetch.
        env={**os.environ, "GIT_NO_LAZY_FETCH": "1", "GIT_TERMINAL_PROMPT": "0"},
    )
    return result.stdout


def commit_sha(value: object) -> str:
    if not isinstance(value, str) or not SHA.fullmatch(value) or not value.strip("0"):
        raise ComparisonUnavailable("missing, invalid, or all-zero event commit")
    return value.lower()


def require_commit(repo: Path, sha: str) -> None:
    if git(repo, "cat-file", "-t", sha).strip() != b"commit":
        raise ComparisonUnavailable("event object is not a commit")


def changed_paths(repo: Path, base: str, head: str) -> list[str]:
    # Treat renames as delete+add: both old AND new path must be classified.
    # NUL separation is essential for spaces, tabs, newlines, and non-UTF8 names.
    raw = git(repo, "diff", "--no-ext-diff", "--no-textconv", "--no-renames",
              "--ignore-submodules=none", "--name-only", "-z", base, head, "--")
    if not raw:
        return []
    if not raw.endswith(b"\0"):
        raise ComparisonUnavailable("incomplete Git path output")
    return [os.fsdecode(path) for path in raw[:-1].split(b"\0")]


def evaluate(event_name: str, event: object, repo: Path) -> Decision:
    """Only a successful, complete comparison may return changed=False."""
    if event_name == "workflow_dispatch":
        return Decision(True, "manual dispatch always builds")
    try:
        if not isinstance(event, dict):
            raise ComparisonUnavailable("event payload is not an object")
        if event_name == "push":
            base = commit_sha(event.get("before"))
            head = commit_sha(event.get("after"))
        elif event_name == "pull_request":
            pr = event.get("pull_request")
            if not isinstance(pr, dict):
                raise ComparisonUnavailable("missing pull request data")
            base_data, head_data = pr.get("base"), pr.get("head")
            if not isinstance(base_data, dict) or not isinstance(head_data, dict):
                raise ComparisonUnavailable("missing pull request commits")
            base = commit_sha(base_data.get("sha"))
            head = commit_sha(head_data.get("sha"))
        else:
            raise ComparisonUnavailable("unsupported event type")

        require_commit(repo, base)
        require_commit(repo, head)
        if event_name == "pull_request":
            # A shallow graph can hide a nearer merge base even when Git finds
            # some common ancestor. Do not claim an unchanged PR from that graph.
            shallow = git(repo, "rev-parse", "--is-shallow-repository").strip()
            if shallow != b"false":
                raise ComparisonUnavailable("incomplete PR history (use fetch-depth: 0)")
            bases = git(repo, "merge-base", "--all", base, head).splitlines()
            if len(bases) != 1:
                raise ComparisonUnavailable("missing or ambiguous merge base")
            base = commit_sha(bases[0].decode("ascii"))

        changed = any(is_app_input(path) for path in changed_paths(repo, base, head))
        return Decision(changed, "application inputs changed" if changed else "no application input changes")
    except (ComparisonUnavailable, OSError, subprocess.SubprocessError, UnicodeError):
        # Avoid printing Git stderr or event data (which can contain untrusted
        # workflow command syntax). An unavailable comparison is never a skip.
        return Decision(True, "comparison unavailable; conservatively building")


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--repo", type=Path, default=Path(os.environ.get("GITHUB_WORKSPACE", ".")))
    args = parser.parse_args(argv)
    event_name = os.environ.get("GITHUB_EVENT_NAME", "")
    if event_name == "workflow_dispatch":
        decision = evaluate(event_name, None, args.repo)
    else:
        try:
            event = json.loads(Path(os.environ.get("GITHUB_EVENT_PATH", "")).read_text(encoding="utf-8"))
        except (OSError, ValueError):
            decision = Decision(True, "event unavailable; conservatively building")
        else:
            decision = evaluate(event_name, event, args.repo)
    value = str(decision.changed).lower()
    print(f"Application changes: {value} ({decision.reason})")
    output = os.environ.get("GITHUB_OUTPUT")
    if output:
        # An output write failure must fail the step, rather than silently let
        # downstream `== 'true'` conditions skip a build due to missing output.
        with open(output, "a", encoding="utf-8") as stream:
            stream.write(f"changed={value}\n")
    else:
        print(f"changed={value}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
