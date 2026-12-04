#!/usr/bin/env python3
"""Builds the archive's WebAssembly plugins into fixtures/plugins and checks the committed binaries.

    mise run fixtures:plugins -- <archive checkout>   extract the plugin sources at the pin, build, write them
    mise run fixtures:check                           fail when a file differs from its checksum

The archive (pyrlyn-archive/cox at 1e4aa23) committed no plugin binary: it built its Rust plugins with a nested cargo
and its Go plugin with TinyGo. cox's host is tested and measured against those plugins, so this script builds them
once from the archive's sources with the toolchains mise.toml pins (Rust 1.99.0 with `wasm32-unknown-unknown`, TinyGo
0.43.0 over Go 1.27.2, the versions the archive used) and commits the result. The archive's cursor-cloud fixture is
WebAssembly text, which kwa does not read (pyrlyn/kwa#17); wasm-tools turns it into a binary.

Each package is written as the archive laid it out, `<package>/plugin.toml` next to its `.wasm`, and
`checksums.json` records the SHA-256 of every file. `check` needs no compiler, only the files. A plugin that does not
build is recorded with the reason and the others are still written.

Standard library only.
"""

from __future__ import annotations

import argparse
import dataclasses
import hashlib
import io
import json
import os
import pathlib
import shutil
import subprocess
import sys
import tarfile
import tempfile
import tomllib
from collections.abc import Callable, Mapping

ROOT = pathlib.Path(__file__).resolve().parent.parent
OUT = ROOT / "fixtures" / "plugins"
MANIFEST_NAME = "checksums.json"
MISE = ROOT / "mise.toml"

ARCHIVE_COMMIT = "1e4aa233785ed7723eefcf105f0343bb220bc078"
WASM_MAGIC = b"\0asm"
WASM_TARGET = "wasm32-unknown-unknown"
# How much of a failed build's output the manifest keeps as the reason.
REASON_LINES = 12

RUST = "rust"
GO = "go"
WAT = "wat"


@dataclasses.dataclass(frozen=True)
class Fixture:
    """One plugin package: where its sources are in the archive and how it is built."""

    package: str
    source: str
    kind: str
    wasm: str
    # The cargo package of a Rust plugin; the WAT file of a text fixture, relative to `source`.
    unit: str = ""
    # The file name of the manifest next to the sources.
    manifest: str = "plugin.toml"


FIXTURES = (
    Fixture("example", "plugins/examples/rust", RUST, "example.wasm", "cox-plugin-example"),
    Fixture("surfaces", "plugins/examples/surfaces", RUST, "surfaces.wasm", "cox-plugin-surfaces"),
    Fixture("jev", "plugins/jev", RUST, "jev.wasm", "cox-plugin-jev"),
    Fixture("cursor", "plugins/cursor", RUST, "cursor.wasm", "cox-plugin-cursor"),
    Fixture("example-go", "plugins/examples/go", GO, "example_go.wasm"),
    Fixture("cursor-cloud", "crates/cox/tests/fixtures/cursor-cloud/plugin", WAT, "plugin.wasm", "plugin.wasm"),
)

# Everything the builds read: the guest workspace and its lock file, the SDKs, the plugin contract crate and the
# root manifest it inherits its package fields from.
SOURCES = (
    "Cargo.toml",
    "crates/cox-plugin-api",
    "plugins/Cargo.toml",
    "plugins/Cargo.lock",
    "plugins/sdk",
    "plugins/sdk-go",
    *(fixture.source for fixture in FIXTURES),
)

# The tools the build needs, as named in mise.toml, and the line each prints for `--version`.
TOOLS = {
    "rust": (["rustc", "--version"], "rustc {}"),
    "go": (["go", "version"], "go version go{}"),
    "tinygo": (["tinygo", "version"], "tinygo version {}"),
    "wasm-tools": (["wasm-tools", "--version"], "wasm-tools {}"),
}

Run = Callable[[list[str], pathlib.Path, Mapping[str, str]], str]


class FixtureError(Exception):
    """A build that cannot go on: a wrong toolchain, an archive without the pinned commit, unsafe archive content."""


class StepFailed(Exception):
    """One plugin's build failed; the message is the tail of the tool's output."""


def run(args: list[str], cwd: pathlib.Path, env: Mapping[str, str]) -> str:
    done = subprocess.run(args, cwd=cwd, env=dict(env), capture_output=True, text=True, check=False)  # noqa: S603
    if done.returncode != 0:
        tail = (done.stderr or done.stdout).strip().splitlines()[-REASON_LINES:]
        raise StepFailed("\n".join([f"{' '.join(args)} exited with {done.returncode}", *tail]))
    return done.stdout


def pins(mise: pathlib.Path = MISE) -> dict[str, str]:
    """The version mise.toml pins for each build tool."""
    tools = tomllib.loads(mise.read_text(encoding="utf-8"))["tools"]
    found = {}
    for name in TOOLS:
        pin = tools.get(name)
        version = pin.get("version") if isinstance(pin, dict) else pin
        if not isinstance(version, str):
            raise FixtureError(f"mise.toml pins no version of {name}")
        found[name] = version
    return found


def check_toolchain(versions: Mapping[str, str], env: Mapping[str, str], runner: Run = run) -> None:
    """Refuses a toolchain other than the pinned one: the checksums would then describe another build."""
    for name, (command, expected) in TOOLS.items():
        try:
            line = runner(command, ROOT, env).strip()
        except (StepFailed, OSError) as error:
            raise FixtureError(f"{name} is not usable; run `mise install` and use `mise run`: {error}") from error
        prefix = expected.format(versions[name])
        if not (line == prefix or line.startswith(prefix + " ")):
            raise FixtureError(f"{name}: expected `{prefix}`, found `{line}`; run it through `mise run`")


def archive_tar(archive: pathlib.Path) -> bytes:
    """The archive's plugin sources at the pinned commit, as git writes them: a tar stream."""
    command = ["git", "-c", "core.fsmonitor=false", "-C", str(archive), "archive", "--format=tar", ARCHIVE_COMMIT]
    done = subprocess.run([*command, *SOURCES], capture_output=True, check=False)  # noqa: S603 - fixed argv
    if done.returncode != 0:
        raise FixtureError(f"git archive in {archive}: {done.stderr.decode(errors='replace').strip()}")
    return done.stdout


def extract(data: bytes, into: pathlib.Path) -> None:
    """Unpacks a tar stream into `into`, refusing any member that would land outside it."""
    with tarfile.open(fileobj=io.BytesIO(data)) as tar:
        try:
            # The data filter refuses absolute paths, `..`, links out of the tree and device files.
            tar.extractall(into, filter="data")
        except tarfile.FilterError as error:
            raise FixtureError(f"unsafe member in the archive: {error}") from error


# Settings of the caller's Rust and Go that would change what is built or where it is cached.
INHERITED_OUT = ("RUSTFLAGS", "RUSTDOCFLAGS", "GOFLAGS", "GOPATH", "GOCACHE", "GOMODCACHE", "GOOS", "GOARCH")


def clean_env(base: Mapping[str, str], work: pathlib.Path) -> dict[str, str]:
    """The environment of every build: private caches under `work`, nothing of the caller's Rust or Go settings."""
    env = {
        key: value
        for key, value in base.items()
        if not key.startswith(("CARGO_", "RUSTC_")) and key not in INHERITED_OUT
    }
    env.update(
        CARGO_HOME=str(work / "cargo-home"),
        CARGO_INCREMENTAL="0",
        GOPATH=str(work / "go-path"),
        GOCACHE=str(work / "go-cache"),
        # The module cache is read-only by default, which would leave the temporary folder undeletable.
        GOFLAGS="-modcacherw",
        GOTOOLCHAIN="local",
    )
    return env


def rust_flags(src: pathlib.Path, env: Mapping[str, str], sysroot: str) -> str:
    """Path remaps so the panic locations in a binary do not name this machine's folders: the same bytes anywhere."""
    remaps = ((src, "/archive"), (pathlib.Path(env["CARGO_HOME"]), "/cargo"), (pathlib.Path(sysroot), "/rust"))
    for path, _ in remaps:
        if " " in str(path):
            raise FixtureError(f"a build path may not contain a space (RUSTFLAGS splits on it): {path}")
    return " ".join(f"--remap-path-prefix={path}={target}" for path, target in remaps)


def build_rust(fixture: Fixture, src: pathlib.Path, work: pathlib.Path, env: Mapping[str, str], runner: Run) -> bytes:
    sysroot = runner(["rustc", "--print", "sysroot"], src, env).strip()
    flags = rust_flags(src, env, sysroot)
    target = work / "cargo-target"
    command = ["cargo", "build", "--release", "--locked", "--target", WASM_TARGET, "-p", fixture.unit]
    runner([*command, "--target-dir", str(target)], src / "plugins", {**env, "RUSTFLAGS": flags})
    artifact = target / WASM_TARGET / "release" / (fixture.unit.replace("-", "_") + ".wasm")
    # Cargo hashes the absolute path of `cox-plugin-api` (it lies outside the guest workspace) into every symbol, so
    # the name section differs per build folder. Without it most plugins are the same bytes from any folder; where
    # the linker orders functions by those symbols (jev), only the order differs, never the code.
    out = work / f"{fixture.package}.wasm"
    runner(["wasm-tools", "strip", "--delete", "^name$", str(artifact), "-o", str(out)], src, env)
    return out.read_bytes()


def build_go(fixture: Fixture, src: pathlib.Path, work: pathlib.Path, env: Mapping[str, str], runner: Run) -> bytes:
    out = work / f"{fixture.package}.wasm"
    # The archive's recipe without DWARF: debug sections hold absolute paths, so the bytes would differ per machine.
    command = ["tinygo", "build", "-o", str(out), "-target", "wasip1", "-buildmode=c-shared", "-no-debug", "."]
    runner(command, src / fixture.source, env)
    return out.read_bytes()


def build_wat(fixture: Fixture, src: pathlib.Path, work: pathlib.Path, env: Mapping[str, str], runner: Run) -> bytes:
    out = work / f"{fixture.package}.wasm"
    runner(["wasm-tools", "parse", str(src / fixture.source / fixture.unit), "-o", str(out)], src, env)
    return out.read_bytes()


BUILDERS = {RUST: build_rust, GO: build_go, WAT: build_wat}


def sha256(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def build_all(src: pathlib.Path, work: pathlib.Path, env: Mapping[str, str], runner: Run = run) -> tuple[dict, dict]:
    """Builds every fixture; returns the files of the packages that built and the reasons of those that did not."""
    files: dict[str, bytes] = {}
    failed: dict[str, str] = {}
    for fixture in FIXTURES:
        try:
            wasm = BUILDERS[fixture.kind](fixture, src, work, env, runner)
            if not wasm.startswith(WASM_MAGIC):
                raise StepFailed(f"{fixture.wasm} is not a WebAssembly binary")
        except (StepFailed, OSError) as error:
            failed[fixture.package] = str(error)
            continue
        files[f"{fixture.package}/{fixture.wasm}"] = wasm
        files[f"{fixture.package}/plugin.toml"] = (src / fixture.source / fixture.manifest).read_bytes()
    return files, failed


def manifest(files: Mapping[str, bytes], failed: Mapping[str, str], versions: Mapping[str, str]) -> str:
    document = {
        "comment": "Written by scripts/plugin_fixtures.py; never edit by hand. `check` compares every file with it.",
        "archive": ARCHIVE_COMMIT,
        "toolchain": dict(sorted(versions.items())),
        "files": {name: sha256(data) for name, data in sorted(files.items())},
        "not_built": dict(sorted(failed.items())),
    }
    return json.dumps(document, indent=2, ensure_ascii=False) + "\n"


def write(out: pathlib.Path, files: Mapping[str, bytes], text: str) -> None:
    """Replaces the fixtures in `out` with `files` and the manifest; nothing outside `out` is touched."""
    if out.exists():
        shutil.rmtree(out)
    for name, data in files.items():
        path = out / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(data)
    (out / MANIFEST_NAME).write_text(text, encoding="utf-8")


def drift(out: pathlib.Path = OUT) -> list[str]:
    """Every difference between the files in `out` and the manifest; empty when they agree."""
    path = out / MANIFEST_NAME
    if not path.is_file():
        return [f"{path} is missing"]
    recorded: dict[str, str] = json.loads(path.read_text(encoding="utf-8"))["files"]
    present = {
        file.relative_to(out).as_posix(): file for file in sorted(out.rglob("*")) if file.is_file() and file != path
    }
    problems = [f"{name}: not in {MANIFEST_NAME}" for name in present if name not in recorded]
    for name, digest in recorded.items():
        if name not in present:
            problems.append(f"{name}: missing")
        elif sha256(present[name].read_bytes()) != digest:
            problems.append(f"{name}: checksum differs from {MANIFEST_NAME}")
    return problems


def build(
    archive: pathlib.Path,
    out: pathlib.Path,
    work: pathlib.Path,
    runner: Run = run,
    sources: Callable[[pathlib.Path], bytes] = archive_tar,
) -> dict[str, str]:
    """The whole rebuild; returns the packages that did not build, with the reason."""
    versions = pins()
    env = clean_env(os.environ, work)
    check_toolchain(versions, env, runner)
    src = work / "src"
    src.mkdir(parents=True)
    extract(sources(archive), src)
    files, failed = build_all(src, work, env, runner)
    if not files:
        raise FixtureError("no plugin built:\n" + "\n".join(f"{name}: {why}" for name, why in failed.items()))
    write(out, files, manifest(files, failed, versions))
    return failed


def main(argv: list[str]) -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    commands = parser.add_subparsers(dest="command", required=True)
    rebuild = commands.add_parser("build")
    rebuild.add_argument("--archive", type=pathlib.Path, required=True, help="a checkout of the archive")
    rebuild.add_argument("--work", type=pathlib.Path, help="an empty folder for sources and caches (default: a temp)")
    commands.add_parser("check")
    args = parser.parse_args(argv)
    if args.command == "check":
        problems = drift()
        for problem in problems:
            print(f"plugin fixtures: {problem}", file=sys.stderr)
        return 1 if problems else 0
    try:
        if args.work is not None:
            if args.work.exists() and any(args.work.iterdir()):
                raise FixtureError(f"{args.work} is not empty")
            failed = build(args.archive, OUT, args.work)
        else:
            with tempfile.TemporaryDirectory(prefix="cox-plugin-fixtures-") as work:
                failed = build(args.archive, OUT, pathlib.Path(work))
    except FixtureError as error:
        print(f"plugin fixtures: {error}", file=sys.stderr)
        return 1
    for name, why in failed.items():
        print(f"plugin fixtures: {name} not built: {why}", file=sys.stderr)
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))

