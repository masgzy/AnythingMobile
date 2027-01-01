"""Pure stdlib tests: no Rust, Android SDK/NDK, network or cache service needed."""
from __future__ import annotations

import importlib.util
import json
import os
from pathlib import Path
import struct
import subprocess
import tempfile
import unittest
from unittest.mock import patch

SCRIPT = Path(__file__).resolve().parents[1] / "rust_cache.py"
SPEC = importlib.util.spec_from_file_location("rust_cache", SCRIPT)
cache = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(cache)


def elf(abi: str, *, align: int = 16384, loads: bool = True) -> bytes:
    cls, machine = cache.ABIS[abi]
    ident = b"\x7fELF" + bytes([cls, 1, 1]) + bytes(9)
    if cls == 2:
        header = struct.pack("<16sHHIQQQIHHHHHH", ident, 3, machine, 1,
                             0, 64, 0, 0, 64, 56, 1, 0, 0, 0)
        ph = struct.pack("<IIQQQQQQ", int(loads), 5, 0, 0, 0, 512, 512, align)
    else:
        header = struct.pack("<16sHHIIIIIHHHHHH", ident, 3, machine, 1,
                             0, 52, 0, 0, 52, 32, 1, 0, 0, 0)
        ph = struct.pack("<IIIIIIII", int(loads), 0, 0, 0, 512, 512, 5, align)
    return (header + ph).ljust(512, b"\x00")


class Fixture(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.base = Path(self.temp.name)
        self.repo = self.base / "repo"
        self.repo.mkdir()
        for name, content in {
            "engine/Cargo.toml": '[package]\nname = "sample"\nversion = "0.1.0"\n',
            "engine/Cargo.lock": "version = 4\n",
            "engine/src/lib.rs": "pub fn example() {}\n",
            "engine/.cargo/config.toml": '[build]\n',
            "engine/build-so.sh": "#!/bin/bash\n",
            "engine/data/dictionary.gz": "dictionary",
            "engine/vendor/local/Cargo.toml": '[package]\nname = "local"\nversion = "0.1.0"\n',
            "engine/vendor/local/src/lib.rs": "// vendor\n",
            ".github/scripts/rust_cache.py": "# validator\n",
            ".github/actions/rust-libs/action.yml": "name: action\n",
        }.items():
            self.put(name, content)
        self.tools = {"rustc": "rustc 1.test", "cargo": "cargo 1.test", "ndk_revision": "29.0.test",
                      "cargo_ndk": "cargo-ndk 4.1.2", "runner_os": "Linux", "runner_arch": "X64",
                      "environment": {"RUSTFLAGS": "digest"}}

    def put(self, name: str, content: str):
        path = self.repo / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(content)
        return path

    def fp(self, **kwargs):
        return cache.fingerprint(self.repo, kwargs.pop("tools", self.tools), **kwargs)

    def libs(self, directory: Path):
        for abi in cache.ABIS:
            (directory / abi).mkdir(parents=True)
            (directory / abi / "libanything.so").write_bytes(elf(abi))
        return directory

    def payload(self):
        source = self.libs(self.base / "build")
        directory = self.base / "payload"
        cache.stage_payload(source, directory, "f" * 64)
        return directory


class FingerprintTests(Fixture):
    def test_deterministic(self):
        self.assertEqual(self.fp(), self.fp())

    def test_every_effective_source_and_build_input_changes_key(self):
        names = ["engine/src/lib.rs", "engine/Cargo.lock", "engine/Cargo.toml",
                 "engine/.cargo/config.toml", "engine/build-so.sh", "engine/data/dictionary.gz",
                 "engine/vendor/local/src/lib.rs", ".github/scripts/rust_cache.py",
                 ".github/actions/rust-libs/action.yml"]
        for name in names:
            with self.subTest(name=name):
                before = self.fp()
                path = self.repo / name
                path.write_text(path.read_text() + "\n# new build input\n")
                self.assertNotEqual(before, self.fp())

    def test_add_remove_and_rename_inputs(self):
        before = self.fp()
        path = self.put("engine/build.rs", "fn main() {}")
        after = self.fp()
        self.assertNotEqual(before, after)
        path.rename(path.with_name("extra-build-input"))
        self.assertNotEqual(after, self.fp())
        path.with_name("extra-build-input").unlink()
        self.assertEqual(before, self.fp())

    def test_executable_bit_is_an_input(self):
        before = self.fp()
        (self.repo / "engine/build-so.sh").chmod(0o755)
        self.assertNotEqual(before, self.fp())

    def test_kotlin_website_signing_and_target_do_not_invalidate(self):
        before = self.fp()
        for name in ("app/src/main/Main.kt", "website/index.html", "keystore.properties",
                     "signing/key.p12", "engine/target/release/generated.rs"):
            self.put(name, "unrelated")
        self.assertEqual(before, self.fp())

    def test_tools_flags_ndk_os_arch_and_image_change_key(self):
        before = self.fp()
        for key in self.tools:
            with self.subTest(key=key):
                changed = dict(self.tools, **{key: "changed"})
                self.assertNotEqual(before, self.fp(tools=changed))
        self.assertNotEqual(before, self.fp(tools=dict(self.tools, runner_image_version="new-image")))

    def test_root_cargo_config_and_toolchain_presence(self):
        for name in (".cargo/config", ".cargo/config.toml", "rust-toolchain.toml", "Cargo.toml", "Cargo.lock"):
            with self.subTest(name=name):
                before = self.fp()
                self.put(name, "# additional input")
                self.assertNotEqual(before, self.fp())

    def test_cargo_home_config_is_hashed(self):
        home = self.base / "cargo-home"
        home.mkdir()
        before = self.fp(cargo_home=home)
        (home / "config.toml").write_text("[build]\n")
        self.assertNotEqual(before, self.fp(cargo_home=home))

    def test_missing_required_input_rejected(self):
        (self.repo / "engine/Cargo.lock").unlink()
        with self.assertRaises(OSError):
            self.fp()

    def test_symlink_source_file_rejected(self):
        outside = self.base / "outside.rs"
        outside.write_text("// outside")
        (self.repo / "engine/src/link.rs").symlink_to(outside)
        with self.assertRaises(cache.CacheError):
            self.fp()

    def test_symlink_source_directory_rejected(self):
        (self.repo / "engine/vendor/link").symlink_to(self.base, target_is_directory=True)
        with self.assertRaises(cache.CacheError):
            self.fp()

    def test_symlink_optional_config_rejected(self):
        (self.repo / "rust-toolchain").symlink_to(self.base / "missing")
        with self.assertRaises(cache.CacheError):
            self.fp()

    def test_external_cargo_path_dependency_rejected(self):
        path = self.repo / "engine/Cargo.toml"
        path.write_text(path.read_text() + '\n[dependencies]\nexternal = { path = "../../external" }\n')
        with self.assertRaises(cache.CacheError):
            self.fp()

    def test_internal_cargo_path_dependency_allowed(self):
        path = self.repo / "engine/Cargo.toml"
        path.write_text(path.read_text() + '\n[dependencies]\nlocal = { path = "vendor/local" }\n')
        self.assertEqual(64, len(self.fp()))

    def test_external_workspace_inherited_path_rejected(self):
        self.put("Cargo.toml", '[workspace.dependencies]\nexternal = { path = "outside" }\n')
        with self.assertRaises(cache.CacheError):
            self.fp()


class MetadataTests(Fixture):
    def ndk(self):
        directory = self.base / "ndk"
        directory.mkdir()
        (directory / "source.properties").write_text("Pkg.Revision = 29.0.12345\n")
        return directory

    @staticmethod
    def version(*args):
        return "cargo-ndk 4.1.2" if args == ("cargo", "ndk", "--version") else "actual " + " ".join(args)

    def test_real_tools_ndk_and_environment_digest_only(self):
        directory = self.ndk()
        with patch.object(cache, "command_version", self.version), patch.dict(os.environ, {
            "RUSTFLAGS": "-C opt-level=2", "KEYSTORE_PASSWORD": "secret-never-read",
            "RUNNER_ARCH": "X64", "RUNNER_OS": "Linux", "ImageVersion": "2027.test",
        }, clear=True):
            result = cache.tool_metadata(directory)
        self.assertEqual("29.0.12345", result["ndk_revision"])
        self.assertEqual("actual rustc -Vv", result["rustc"])
        self.assertEqual("actual cargo -Vv", result["cargo"])
        self.assertNotIn("secret-never-read", json.dumps(result))
        self.assertNotIn("-C opt-level=2", json.dumps(result))
        self.assertEqual(cache.digest(b"-C opt-level=2"), result["environment"]["RUSTFLAGS"])

    def test_missing_ndk_revision_rejected(self):
        directory = self.ndk()
        (directory / "source.properties").write_text("Pkg.Desc = invalid\n")
        with self.assertRaises(cache.CacheError):
            cache.tool_metadata(directory)

    def test_cargo_ndk_pin_does_not_require_installation_on_hit(self):
        directory = self.ndk()
        with patch.object(cache, "command_version", side_effect=["rustc actual", "cargo actual"]) as command:
            result = cache.tool_metadata(directory)
        self.assertEqual("cargo-ndk 4.1.2", result["cargo_ndk"])
        self.assertEqual(2, command.call_count)


class NdkResolutionTests(Fixture):
    def ndk(self, name):
        directory = self.base / name
        directory.mkdir(parents=True)
        (directory / "source.properties").write_text("Pkg.Revision = 29.0.1\n")
        return directory

    def resolve(self, **environment):
        script = SCRIPT.parents[2] / "engine/build-so.sh"
        return subprocess.run(["bash", str(script), "--print-ndk"], cwd=self.base,
                              env={"PATH": os.defpath, "HOME": str(self.base), **environment},
                              text=True, capture_output=True, check=False)

    def test_explicit_home_wins_and_does_not_create_output(self):
        home, root, latest = [self.ndk(name) for name in ("home", "root", "latest")]
        result = self.resolve(ANDROID_NDK_HOME=str(home), ANDROID_NDK_ROOT=str(root),
                              ANDROID_NDK_LATEST_HOME=str(latest))
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(str(home), result.stdout.strip())
        self.assertFalse((self.repo / "app").exists())

    def test_root_then_latest_fallback(self):
        root, latest = self.ndk("root"), self.ndk("latest")
        result = self.resolve(ANDROID_NDK_ROOT=str(root), ANDROID_NDK_LATEST_HOME=str(latest))
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(str(root), result.stdout.strip())
        result = self.resolve(ANDROID_NDK_LATEST_HOME=str(latest))
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(str(latest), result.stdout.strip())

    def test_invalid_explicit_path_never_falls_back(self):
        latest = self.ndk("latest")
        result = self.resolve(ANDROID_NDK_HOME=str(self.base / "missing"),
                              ANDROID_NDK_LATEST_HOME=str(latest))
        self.assertNotEqual(0, result.returncode)
        self.assertEqual("", result.stdout)

    def test_android_home_discovery(self):
        sdk = self.base / "sdk"
        selected = self.ndk("sdk/ndk/29.0.1")
        result = self.resolve(ANDROID_HOME=str(sdk))
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(str(selected), result.stdout.strip())

    def test_selected_alias_is_canonicalized(self):
        directory = self.ndk("real")
        alias = self.base / "alias"
        alias.symlink_to(directory, target_is_directory=True)
        result = self.resolve(ANDROID_NDK_HOME=str(alias))
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(str(directory), result.stdout.strip())

    def test_ambiguous_nested_ndk_version_rejected(self):
        directory = self.ndk("ndk")
        self.ndk("ndk/30.0.1")
        result = self.resolve(ANDROID_NDK_HOME=str(directory))
        self.assertNotEqual(0, result.returncode)
        self.assertEqual("", result.stdout)


class ElfTests(unittest.TestCase):
    def test_three_abis_valid_at_16kb_or_64kb(self):
        for abi in cache.ABIS:
            for align in (16384, 65536):
                with self.subTest(abi=abi, align=align):
                    cache.validate_elf(elf(abi, align=align), abi)

    def test_alignment_below_16kb_or_non_power_two(self):
        for abi in cache.ABIS:
            for align in (0, 1, 4096, 32769):
                with self.subTest(abi=abi, align=align), self.assertRaises(cache.CacheError):
                    cache.validate_elf(elf(abi, align=align), abi)

    def test_missing_load_segment(self):
        for abi in cache.ABIS:
            with self.subTest(abi=abi), self.assertRaises(cache.CacheError):
                cache.validate_elf(elf(abi, loads=False), abi)

    def test_wrong_machine_class_type_endianness_or_version(self):
        for offset, value in ((18, 0), (4, 1), (16, 2), (5, 2), (6, 0), (20, 0)):
            content = bytearray(elf("arm64-v8a"))
            content[offset] = value
            with self.subTest(offset=offset), self.assertRaises(cache.CacheError):
                cache.validate_elf(content, "arm64-v8a")

    def test_invalid_and_truncated_headers(self):
        for content in (b"", b"not ELF", elf("x86_64")[:63], elf("x86_64")[:100]):
            with self.subTest(size=len(content)), self.assertRaises(cache.CacheError):
                cache.validate_elf(content, "x86_64")
        for offset, fmt, value in ((32, "<Q", 10**9), (54, "<H", 0), (56, "<H", 0), (56, "<H", 65535)):
            content = bytearray(elf("x86_64"))
            struct.pack_into(fmt, content, offset, value)
            with self.subTest(offset=offset, value=value), self.assertRaises(cache.CacheError):
                cache.validate_elf(content, "x86_64")

    def test_incongruent_load_offset_and_invalid_bounds(self):
        for offset, value in ((64 + 8, 1), (64 + 32, 10000), (64 + 40, 100)):
            content = bytearray(elf("x86_64"))
            struct.pack_into("<Q", content, offset, value)
            with self.subTest(offset=offset), self.assertRaises(cache.CacheError):
                cache.validate_elf(content, "x86_64")

    def test_every_load_must_be_aligned(self):
        content = bytearray(elf("x86_64"))
        struct.pack_into("<H", content, 56, 2)
        content[120:176] = struct.pack("<IIQQQQQQ", 1, 5, 0, 0, 0, 512, 512, 4096)
        with self.assertRaises(cache.CacheError):
            cache.validate_elf(content, "x86_64")


class PayloadTests(Fixture):
    def test_stage_verify_and_install_without_signing_material(self):
        directory = self.payload()
        cache.verify_payload(directory, "f" * 64)
        destination = self.base / "jniLibs"
        cache.install_libraries(directory, destination)
        self.assertEqual(set(cache.ABIS), {path.name for path in destination.iterdir()})
        manifest = json.loads((directory / cache.MANIFEST).read_text())
        self.assertEqual({"schema", "fingerprint", "libraries"}, set(manifest))
        self.assertEqual(4, len(cache.tree_files(directory)))

    def test_mismatch_fingerprint(self):
        directory = self.payload()
        with self.assertRaises(cache.CacheError):
            cache.verify_payload(directory, "a" * 64)

    def test_tampered_library_even_if_elf_remains_valid(self):
        directory = self.payload()
        path = directory / "x86_64/libanything.so"
        path.write_bytes(path.read_bytes()[:-1] + b"X")
        with self.assertRaises(cache.CacheError):
            cache.verify_payload(directory, "f" * 64)

    def test_tampered_manifest(self):
        directory = self.payload()
        manifest = json.loads((directory / cache.MANIFEST).read_text())
        manifest["libraries"]["x86_64"]["sha256"] = "0" * 64
        (directory / cache.MANIFEST).write_text(json.dumps(manifest))
        with self.assertRaises(cache.CacheError):
            cache.verify_payload(directory, "f" * 64)

    def test_missing_abi_or_manifest_rejected(self):
        directory = self.payload()
        (directory / "armeabi-v7a/libanything.so").unlink()
        with self.assertRaises(cache.CacheError):
            cache.verify_payload(directory, "f" * 64)
        (directory / cache.MANIFEST).unlink()
        with self.assertRaises(cache.CacheError):
            cache.verify_payload(directory, "f" * 64)

    def test_extra_file_and_empty_directory_rejected(self):
        directory = self.payload()
        path = directory / "unexpected.apk"
        path.write_bytes(b"APK")
        with self.assertRaises(cache.CacheError):
            cache.verify_payload(directory, "f" * 64)
        path.unlink()
        (directory / "x86_64/extra").mkdir()
        with self.assertRaises(cache.CacheError):
            cache.verify_payload(directory, "f" * 64)

    def test_traversal_keys_do_not_select_paths(self):
        directory = self.payload()
        manifest = json.loads((directory / cache.MANIFEST).read_text())
        manifest["libraries"]["../../outside"] = manifest["libraries"].pop("x86_64")
        (directory / cache.MANIFEST).write_text(json.dumps(manifest))
        with self.assertRaises(cache.CacheError):
            cache.verify_payload(directory, "f" * 64)

    def test_payload_symlink_rejected(self):
        directory = self.payload()
        path = directory / "x86_64/libanything.so"
        path.unlink()
        outside = self.base / "outside.so"
        outside.write_bytes(elf("x86_64"))
        path.symlink_to(outside)
        with self.assertRaises(cache.CacheError):
            cache.verify_payload(directory, "f" * 64)

    def test_destination_symlink_never_followed(self):
        directory = self.payload()
        destination = self.base / "jniLibs"
        destination.mkdir()
        outside = self.base / "outside"
        outside.mkdir()
        (destination / "arm64-v8a").symlink_to(outside, target_is_directory=True)
        with self.assertRaises(cache.CacheError):
            cache.install_libraries(directory, destination)
        self.assertEqual([], list(outside.iterdir()))

    def test_destination_hardlink_does_not_overwrite_outside_file(self):
        directory = self.payload()
        destination = self.base / "jniLibs"
        (destination / "arm64-v8a").mkdir(parents=True)
        outside = self.base / "precious"
        outside.write_bytes(b"keep me")
        os.link(outside, destination / "arm64-v8a/libanything.so")
        cache.install_libraries(directory, destination)
        self.assertEqual(b"keep me", outside.read_bytes())
        self.assertEqual(elf("arm64-v8a"), (destination / "arm64-v8a/libanything.so").read_bytes())

    def test_new_build_bad_elf_rejected_before_staging(self):
        source = self.libs(self.base / "build")
        (source / "arm64-v8a/libanything.so").write_bytes(elf("arm64-v8a", align=4096))
        with self.assertRaises(cache.CacheError):
            cache.stage_payload(source, self.base / "stage", "f" * 64)

    def test_stage_must_be_empty(self):
        directory = self.payload()
        with self.assertRaises(cache.CacheError):
            cache.stage_payload(directory, directory, "f" * 64)

    def test_prepare_preserves_untrusted_files_without_following_nested_symlinks(self):
        directory = self.base / "cache"
        directory.mkdir()
        outside = self.base / "outside"
        outside.mkdir()
        (outside / "precious").write_text("keep")
        (directory / "nested").symlink_to(outside, target_is_directory=True)
        cache.prepare_directory(directory)
        self.assertEqual([], list(directory.iterdir()))
        self.assertEqual("keep", (outside / "precious").read_text())
        self.assertEqual(1, len(list(self.base.glob("cache.rejected-*"))))

    def test_prepare_rejects_symlink_root(self):
        directory = self.base / "cache"
        outside = self.base / "outside"
        outside.mkdir()
        directory.symlink_to(outside, target_is_directory=True)
        with self.assertRaises(cache.CacheError):
            cache.prepare_directory(directory)


if __name__ == "__main__":
    unittest.main()
