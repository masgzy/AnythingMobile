#!/usr/bin/env python3
"""Exact, fail-closed Android Rust library cache (Python 3.11+, stdlib only).

The cache contains exactly three ELF libraries and a digest-only manifest. It is
not a general Cargo cache. Source names/content, tool identities and relevant
build environment are hashed; no raw environment values enter the manifest.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import os
from pathlib import Path
import platform
import re
import stat
import struct
import subprocess
import sys
import tempfile
import tomllib
import uuid

SCHEMA = 1
ABIS = {"arm64-v8a": (2, 183), "armeabi-v7a": (1, 40), "x86_64": (2, 62)}
MANIFEST = "manifest.json"
CARGO_NDK_VERSION = "4.1.2"
SPEC = {"abis": list(ABIS), "api": 24, "profile": "release", "locked": True,
        "cargo_ndk_pin": CARGO_NDK_VERSION}


class CacheError(ValueError):
    pass


def canonical(value: object) -> bytes:
    return json.dumps(value, sort_keys=True, separators=(",", ":"), ensure_ascii=True).encode()


def digest(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def no_symlinks(path: Path) -> None:
    """Check every existing component, without resolving away a symlink first."""
    path = Path(os.path.abspath(path))
    for part in [*reversed(path.parents), path]:
        if part.is_symlink():
            raise CacheError(f"symlink is not permitted: {part}")


def regular_bytes(path: Path) -> bytes:
    no_symlinks(path)
    if not stat.S_ISREG(path.stat().st_mode):
        raise CacheError(f"not a regular file: {path}")
    return path.read_bytes()


def tree_files(root: Path, *, skip: set[str] | None = None) -> list[Path]:
    no_symlinks(root)
    if not root.is_dir():
        raise CacheError(f"missing input directory: {root}")
    result = []
    for entry in sorted(root.iterdir()):
        if entry.name in (skip or set()):
            continue
        no_symlinks(entry)
        if entry.is_dir():
            result.extend(tree_files(entry))
        elif entry.is_file():
            result.append(entry)
        else:
            raise CacheError(f"unsupported input file: {entry}")
    return result


def source_records(repo: Path, cargo_home: Path | None = None) -> list[tuple[str, str]]:
    """Hash *all* engine inputs, including vendored code/data/new build.rs files.

    Only engine/target is excluded. External path dependencies are rejected rather
    than silently omitted. Kotlin, website and signing material are never read.
    """
    repo = Path(os.path.abspath(repo))
    no_symlinks(repo)
    engine = repo / "engine"
    required = [engine / "Cargo.toml", engine / "Cargo.lock", engine / "build-so.sh",
                repo / ".github/scripts/rust_cache.py",
                repo / ".github/actions/rust-libs/action.yml"]
    for path in required:
        regular_bytes(path)
    paths = set(tree_files(engine, skip={"target", ".git"}))
    paths.update(tree_files(repo / ".github/actions/rust-libs"))
    paths.add(repo / ".github/scripts/rust_cache.py")
    records = []
    # Cargo reads config from CWD through filesystem root, plus CARGO_HOME.
    for index, directory in enumerate([engine, *engine.parents]):
        for name in (".cargo/config", ".cargo/config.toml", "rust-toolchain", "rust-toolchain.toml"):
            path = directory / name
            no_symlinks(path)
            label = f"ancestor-{index}/{name}"
            records.append((label, digest(regular_bytes(path)) if path.exists() else "missing"))
    if cargo_home is not None:
        for name in ("config", "config.toml"):
            path = cargo_home / name
            no_symlinks(path)
            records.append((f"cargo-home/{name}", digest(regular_bytes(path)) if path.exists() else "missing"))
    for name in ("Cargo.toml", "Cargo.lock"):
        path = repo / name
        no_symlinks(path)
        records.append((f"root/{name}", digest(regular_bytes(path)) if path.exists() else "missing"))
        if name == "Cargo.toml" and path.exists():
            # Workspace-inherited dependencies/patches must obey the same bounds.
            paths.add(path)
    for path in sorted(paths):
        content = regular_bytes(path)
        if path.name == "Cargo.toml":
            manifest = tomllib.loads(content.decode())
            # Include local dependency/target source paths only within the hashed tree.
            def check_paths(value: object) -> None:
                if isinstance(value, dict):
                    for key, child in value.items():
                        if key == "path" and isinstance(child, str):
                            candidate = path.parent / child
                            no_symlinks(candidate)
                            if not candidate.resolve().is_relative_to(engine):
                                raise CacheError(f"Cargo path outside engine is not cacheable: {path}")
                        else:
                            check_paths(child)
                elif isinstance(value, list):
                    for child in value:
                        check_paths(child)
            check_paths(manifest)
        records.append((path.relative_to(repo).as_posix(),
                        digest(canonical({"content": digest(content), "executable": path.stat().st_mode & 0o111}))))
    return sorted(records)


def fingerprint(repo: Path, metadata: dict, cargo_home: Path | None = None) -> str:
    return digest(canonical({"schema": SCHEMA, "spec": SPEC,
                             "sources": source_records(repo, cargo_home), "tools": metadata}))


def command_version(*args: str) -> str:
    return subprocess.check_output(args, text=True, stderr=subprocess.STDOUT).strip()


def tool_metadata(ndk: Path) -> dict:
    properties = regular_bytes(ndk / "source.properties")
    match = re.search(rb"^\s*Pkg\.Revision\s*=\s*([^\r\n]+)", properties, re.M)
    if not match:
        raise CacheError("selected NDK has no Pkg.Revision")
    # Only digests of selected build-environment values leave this process.
    prefixes = ("CARGO_", "RUST", "CC_", "CXX_", "CFLAGS_", "CXXFLAGS_", "AR_", "LDFLAGS_", "BINDGEN_", "ANDROID_", "NDK_")
    names = {"CC", "CXX", "CFLAGS", "CXXFLAGS", "AR", "LDFLAGS", "HOST_CC", "HOST_CXX",
             "ANDROID_NDK_HOME", "ANDROID_NDK_ROOT", "ANDROID_NDK_LATEST_HOME", "ANDROID_HOME",
             "SDKROOT", "MACOSX_DEPLOYMENT_TARGET", "SOURCE_DATE_EPOCH", "TARGET", "HOST"}
    env = {key: digest(value.encode()) for key, value in os.environ.items()
           if key.startswith(prefixes) or key in names}
    return {"rustc": command_version("rustc", "-Vv"), "cargo": command_version("cargo", "-Vv"),
            # build-so.sh installs and checks this exact pin, only on a miss.
            # No need to compile cargo-ndk itself just to accept cached .so files.
            "cargo_ndk": f"cargo-ndk {CARGO_NDK_VERSION}", "ndk_revision": match[1].decode().strip(),
            "ndk_properties_sha256": digest(properties),
            "runner_os": os.environ.get("RUNNER_OS", platform.system()),
            "runner_arch": os.environ.get("RUNNER_ARCH", platform.machine()),
            "runner_image": os.environ.get("ImageOS", ""),
            "runner_image_version": os.environ.get("ImageVersion", ""), "environment": env}


def validate_elf(data: bytes, abi: str) -> None:
    expected_class, expected_machine = ABIS[abi]
    if len(data) < 16 or data[:4] != b"\x7fELF" or data[4] != expected_class or data[5:7] != b"\x01\x01":
        raise CacheError(f"{abi}: incorrect ELF magic/class/endianness/version")
    is64 = expected_class == 2
    header_size, ph_size = (64, 56) if is64 else (52, 32)
    if len(data) < header_size:
        raise CacheError(f"{abi}: truncated ELF header")
    elf_type, machine, version = struct.unpack_from("<HHI", data, 16)
    if (elf_type, machine, version) != (3, expected_machine, 1):
        raise CacheError(f"{abi}: not an ELF shared library for the expected machine")
    phoff = struct.unpack_from("<Q" if is64 else "<I", data, 32 if is64 else 28)[0]
    ehsize, phentsize, phnum = struct.unpack_from("<HHH", data, 52 if is64 else 40)
    if ehsize != header_size or phentsize != ph_size or not 0 < phnum < 65535 or phoff < header_size or phoff + phnum * ph_size > len(data):
        raise CacheError(f"{abi}: malformed/truncated ELF program headers")
    loads = 0
    for index in range(phnum):
        fields = struct.unpack_from("<IIQQQQQQ" if is64 else "<IIIIIIII", data, phoff + index * ph_size)
        if fields[0] != 1:
            continue
        loads += 1
        if is64:
            _, _, offset, vaddr, _, filesz, memsz, align = fields
        else:
            _, offset, vaddr, _, filesz, memsz, _, align = fields
        if align < 16384 or align & (align - 1) or offset % align != vaddr % align:
            raise CacheError(f"{abi}: LOAD is not 16KB aligned")
        if offset + filesz > len(data) or filesz > memsz:
            raise CacheError(f"{abi}: malformed LOAD bounds")
    if not loads:
        raise CacheError(f"{abi}: no ELF LOAD segments")


def library_records(directory: Path) -> dict:
    records = {}
    for abi in ABIS:
        content = regular_bytes(directory / abi / "libanything.so")
        validate_elf(content, abi)
        records[abi] = {"sha256": digest(content), "size": len(content)}
    return records


def verify_payload(directory: Path, expected: str) -> None:
    files = tree_files(directory)
    allowed = {MANIFEST, *(f"{abi}/libanything.so" for abi in ABIS)}
    if {path.relative_to(directory).as_posix() for path in files} != allowed:
        raise CacheError("cache must contain exactly manifest + three ABI libraries")
    # Empty unexpected directories are not valid payload either.
    if {path.name for path in directory.iterdir()} != {MANIFEST, *ABIS}:
        raise CacheError("unexpected cache directory entries")
    for abi in ABIS:
        if {path.name for path in (directory / abi).iterdir()} != {"libanything.so"}:
            raise CacheError(f"unexpected entries in {abi}")
    raw = regular_bytes(directory / MANIFEST)
    if len(raw) > 16384:
        raise CacheError("oversized manifest")
    manifest = json.loads(raw)
    wanted = {"schema": SCHEMA, "fingerprint": expected, "libraries": library_records(directory)}
    if manifest != wanted:
        raise CacheError("cache manifest fingerprint/content hashes do not match")


def install_libraries(source: Path, destination: Path) -> None:
    library_records(source)
    no_symlinks(destination)
    destination.mkdir(parents=True, exist_ok=True)
    for abi in ABIS:
        directory = destination / abi
        no_symlinks(directory)
        directory.mkdir(exist_ok=True)
        target = directory / "libanything.so"
        no_symlinks(target)
        if target.exists() and not target.is_file():
            raise CacheError(f"not a regular library destination: {target}")
        # Atomic replacement also avoids modifying another file through a hardlink.
        content = regular_bytes(source / abi / "libanything.so")
        fd, temporary = tempfile.mkstemp(prefix=".libanything-", dir=directory)
        with os.fdopen(fd, "wb") as output:
            output.write(content)
        os.replace(temporary, target)


def stage_payload(source: Path, directory: Path, expected: str) -> None:
    records = library_records(source)
    no_symlinks(directory)
    directory.mkdir(parents=True, exist_ok=True)
    # Only a fresh, action-owned directory may be used. Never recursively delete
    # attacker-controlled restored paths. An invalid restore gets a new directory.
    if any(directory.iterdir()):
        raise CacheError("staging directory must be empty")
    install_libraries(source, directory)
    (directory / MANIFEST).write_bytes(canonical({"schema": SCHEMA, "fingerprint": expected, "libraries": records}))
    verify_payload(directory, expected)


def prepare_directory(directory: Path) -> None:
    """Preserve invalid restores without deleting or traversing their contents."""
    directory = Path(os.path.abspath(directory))
    no_symlinks(directory)
    if directory.exists():
        if not directory.is_dir():
            raise CacheError(f"not an action staging directory: {directory}")
        if any(directory.iterdir()):
            rejected = directory.with_name(f"{directory.name}.rejected-{uuid.uuid4().hex}")
            # Both absolute paths share the checked parent; never move a root.
            if directory.parent == directory or rejected.exists():
                raise CacheError("unsafe staging directory")
            directory.rename(rejected)
    directory.mkdir(parents=True, exist_ok=True)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    fp = commands.add_parser("fingerprint")
    fp.add_argument("--root", required=True, type=Path)
    fp.add_argument("--ndk", required=True, type=Path)
    prepare = commands.add_parser("prepare")
    prepare.add_argument("--directory", required=True, type=Path)
    for name in ("verify", "stage"):
        sub = commands.add_parser(name)
        sub.add_argument("--directory", required=True, type=Path)
        sub.add_argument("--fingerprint", required=True)
        if name == "stage":
            sub.add_argument("--source", required=True, type=Path)
        else:
            sub.add_argument("--install", type=Path)
    args = parser.parse_args()
    try:
        if args.command == "fingerprint":
            value = fingerprint(args.root, tool_metadata(args.ndk), Path(os.environ.get("CARGO_HOME", str(Path.home() / ".cargo"))))
            print(f"fingerprint={value}")
            print(f"cache-key=rust-libs-v{SCHEMA}-{value}")
        elif args.command == "prepare":
            prepare_directory(args.directory)
        elif args.command == "verify":
            verify_payload(args.directory, args.fingerprint)
            if args.install:
                install_libraries(args.directory, args.install)
            print("Rust libraries: verified all three ABI ELF files, 16KB LOAD alignment and manifest hashes")
        elif args.command == "stage":
            stage_payload(args.source, args.directory, args.fingerprint)
            print("Rust libraries: newly built payload verified")
    except (OSError, ValueError, struct.error, subprocess.SubprocessError) as error:
        print(f"Rust cache rejected: {error}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
