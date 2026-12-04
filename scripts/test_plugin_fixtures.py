"""Tests of plugin_fixtures.py against fake tools: no compiler, no network, no archive checkout."""

from __future__ import annotations

import io
import json
import pathlib
import tarfile
import tempfile
import unittest
from collections.abc import Mapping

import plugin_fixtures

VERSIONS = {"rust": "1.99.0", "go": "1.27.2", "tinygo": "0.43.0", "wasm-tools": "1.263.0"}
WASM = plugin_fixtures.WASM_MAGIC + b"\x01\x00\x00\x00"


def tar_of(members: Mapping[str, bytes]) -> bytes:
    buffer = io.BytesIO()
    with tarfile.open(fileobj=buffer, mode="w") as tar:
        for name, data in members.items():
            info = tarfile.TarInfo(name)
            info.size = len(data)
            tar.addfile(info, io.BytesIO(data))
    return buffer.getvalue()


def sources() -> dict[str, bytes]:
    """The archive as the builds see it: a manifest next to every plugin, a WAT file for the text fixture."""
    files = {
        f"{fixture.source}/plugin.toml": f'id = "{fixture.package}"\n'.encode() for fixture in plugin_fixtures.FIXTURES
    }
    files["crates/cox/tests/fixtures/cursor-cloud/plugin/plugin.wasm"] = b"(module)"
    return files


class FakeTools:
    """Answers `--version` with the pinned versions and writes a module wherever a build names its output."""

    def __init__(self, versions: Mapping[str, str] = VERSIONS, failing: str = "", output: bytes = WASM) -> None:
        self.versions = versions
        self.failing = failing
        self.output = output
        self.calls: list[tuple[list[str], Mapping[str, str]]] = []

    def __call__(self, args: list[str], cwd: pathlib.Path, env: Mapping[str, str]) -> str:
        self.calls.append((args, env))
        versions = self.versions
        match args:
            case ["rustc", "--version"]:
                return f"rustc {versions['rust']} (b940084d7 2026-09-28)\n"
            case ["go", "version"]:
                return f"go version go{versions['go']} darwin/arm64\n"
            case ["tinygo", "version"]:
                return f"tinygo version {versions['tinygo']} darwin/arm64 (using go version go1.27.2)\n"
            case ["wasm-tools", "--version"]:
                return f"wasm-tools {versions['wasm-tools']} (7a2fa422c 2026-10-30)\n"
            case ["rustc", "--print", "sysroot"]:
                return "/toolchains/1.99.0\n"
        if self.failing and self.failing in args:
            raise plugin_fixtures.StepFailed(f"{args[0]} failed for {self.failing}")
        if args[:2] == ["cargo", "build"]:
            unit = args[args.index("-p") + 1]
            target = pathlib.Path(args[args.index("--target-dir") + 1])
            artifact = target / plugin_fixtures.WASM_TARGET / "release" / (unit.replace("-", "_") + ".wasm")
            artifact.parent.mkdir(parents=True, exist_ok=True)
            artifact.write_bytes(self.output)
        elif "-o" in args:
            pathlib.Path(args[args.index("-o") + 1]).write_bytes(self.output)
        return ""

    def commands(self) -> list[list[str]]:
        return [args for args, _ in self.calls]


class FixturesTest(unittest.TestCase):
    def setUp(self) -> None:
        self.dir = tempfile.TemporaryDirectory()
        self.root = pathlib.Path(self.dir.name)
        self.out = self.root / "fixtures" / "plugins"

    def tearDown(self) -> None:
        self.dir.cleanup()

    def build(self, tools: FakeTools, members: Mapping[str, bytes] | None = None) -> dict[str, str]:
        archive = tar_of(sources() if members is None else members)
        return plugin_fixtures.build(self.root / "archive", self.out, self.root / "work", tools, lambda _: archive)

    def test_writes_every_package_and_a_manifest_that_checks(self) -> None:
        failed = self.build(FakeTools())

        self.assertEqual({}, failed)
        for fixture in plugin_fixtures.FIXTURES:
            self.assertEqual(WASM, (self.out / fixture.package / fixture.wasm).read_bytes())
            self.assertTrue((self.out / fixture.package / "plugin.toml").is_file())
        recorded = json.loads((self.out / plugin_fixtures.MANIFEST_NAME).read_text(encoding="utf-8"))
        self.assertEqual(plugin_fixtures.ARCHIVE_COMMIT, recorded["archive"])
        self.assertEqual(VERSIONS, recorded["toolchain"])
        self.assertEqual([], plugin_fixtures.drift(self.out))

    def test_a_plugin_that_fails_is_recorded_and_the_others_are_written(self) -> None:
        failed = self.build(FakeTools(failing="cox-plugin-jev"))

        self.assertEqual(["jev"], list(failed))
        self.assertIn("cox-plugin-jev", failed["jev"])
        self.assertFalse((self.out / "jev").exists())
        self.assertTrue((self.out / "example" / "example.wasm").is_file())
        recorded = json.loads((self.out / plugin_fixtures.MANIFEST_NAME).read_text(encoding="utf-8"))
        self.assertEqual(failed, recorded["not_built"])
        self.assertEqual([], plugin_fixtures.drift(self.out))

    def test_output_that_is_not_a_module_counts_as_a_failure(self) -> None:
        with self.assertRaises(plugin_fixtures.FixtureError):
            self.build(FakeTools(output=b"(module)"))

        self.assertFalse(self.out.exists())

    def test_refuses_a_toolchain_other_than_the_pin(self) -> None:
        tools = FakeTools(versions={**VERSIONS, "rust": "1.100.0"})

        with self.assertRaisesRegex(plugin_fixtures.FixtureError, "rustc 1.99.0"):
            self.build(tools)

        self.assertNotIn("cargo", [args[0] for args in tools.commands()])

    def test_a_version_that_only_starts_like_the_pin_is_refused(self) -> None:
        with self.assertRaises(plugin_fixtures.FixtureError):
            plugin_fixtures.check_toolchain(VERSIONS, {}, FakeTools(versions={**VERSIONS, "go": "1.27.20"}))

    def test_rust_builds_remap_local_paths_and_drop_the_caller_settings(self) -> None:
        tools = FakeTools()
        caller = {"RUSTFLAGS": "-C opt-level=0", "CARGO_TARGET_DIR": "/x", "PATH": "/bin"}
        env = plugin_fixtures.clean_env(caller, self.root)

        self.assertNotIn("CARGO_TARGET_DIR", env)
        self.assertEqual("/bin", env["PATH"])
        plugin_fixtures.build_rust(plugin_fixtures.FIXTURES[0], self.root / "src", self.root, env, tools)

        cargo = next((args, env) for args, env in tools.calls if args[0] == "cargo")
        self.assertIn("--locked", cargo[0])
        flags = cargo[1]["RUSTFLAGS"]
        self.assertIn(f"--remap-path-prefix={self.root / 'src'}=/archive", flags)
        self.assertIn("--remap-path-prefix=/toolchains/1.99.0=/rust", flags)
        self.assertNotIn("opt-level", flags)
        self.assertIn(["wasm-tools", "strip", "--delete", "^name$"], [args[:4] for args in tools.commands()])

    def test_the_go_build_drops_debug_information(self) -> None:
        tools = FakeTools()
        go = next(fixture for fixture in plugin_fixtures.FIXTURES if fixture.kind == plugin_fixtures.GO)

        plugin_fixtures.build_go(go, self.root / "src", self.root, {}, tools)

        self.assertIn("-no-debug", tools.commands()[0])

    def test_extract_refuses_a_member_outside_the_folder(self) -> None:
        into = self.root / "src"
        into.mkdir()

        with self.assertRaises(plugin_fixtures.FixtureError):
            plugin_fixtures.extract(tar_of({"../escape.txt": b"x"}), into)

        self.assertFalse((self.root / "escape.txt").exists())

    def test_reads_the_pins_from_mise_toml(self) -> None:
        mise = self.root / "mise.toml"
        mise.write_text(
            '[tools]\nrust = { version = "1.99.0", targets = "wasm32-unknown-unknown" }\n'
            'go = "1.27.2"\ntinygo = "0.43.0"\nwasm-tools = "1.263.0"\n',
            encoding="utf-8",
        )

        self.assertEqual(VERSIONS, plugin_fixtures.pins(mise))

    def test_a_missing_pin_is_an_error(self) -> None:
        mise = self.root / "mise.toml"
        mise.write_text('[tools]\ngo = "1.27.2"\n', encoding="utf-8")

        with self.assertRaises(plugin_fixtures.FixtureError):
            plugin_fixtures.pins(mise)


class DriftTest(unittest.TestCase):
    def setUp(self) -> None:
        self.dir = tempfile.TemporaryDirectory()
        self.out = pathlib.Path(self.dir.name)
        files = {"example/example.wasm": WASM, "example/plugin.toml": b'id = "example"\n'}
        plugin_fixtures.write(self.out, files, plugin_fixtures.manifest(files, {}, VERSIONS))

    def tearDown(self) -> None:
        self.dir.cleanup()

    def test_agrees_after_a_write(self) -> None:
        self.assertEqual([], plugin_fixtures.drift(self.out))

    def test_a_changed_binary_is_reported(self) -> None:
        (self.out / "example" / "example.wasm").write_bytes(WASM + b"\x00")

        self.assertEqual(
            ["example/example.wasm: checksum differs from checksums.json"],
            plugin_fixtures.drift(self.out),
        )

    def test_a_missing_and_an_unlisted_file_are_reported(self) -> None:
        (self.out / "example" / "plugin.toml").unlink()
        (self.out / "stray.wasm").write_bytes(WASM)

        self.assertEqual(
            ["stray.wasm: not in checksums.json", "example/plugin.toml: missing"],
            plugin_fixtures.drift(self.out),
        )

    def test_without_a_manifest_nothing_passes(self) -> None:
        (self.out / plugin_fixtures.MANIFEST_NAME).unlink()

        self.assertEqual(1, len(plugin_fixtures.drift(self.out)))

    def test_the_committed_fixtures_match_their_manifest(self) -> None:
        self.assertEqual([], plugin_fixtures.drift(plugin_fixtures.OUT))


class LayoutTest(unittest.TestCase):
    def test_package_names_are_plain_folder_names(self) -> None:
        for fixture in plugin_fixtures.FIXTURES:
            self.assertRegex(fixture.package, r"^[a-z0-9][a-z0-9-]*$")

    def test_every_plugin_source_is_extracted(self) -> None:
        for fixture in plugin_fixtures.FIXTURES:
            self.assertIn(fixture.source, plugin_fixtures.SOURCES)


if __name__ == "__main__":
    unittest.main()
