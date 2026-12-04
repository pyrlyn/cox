#!/usr/bin/env python3
"""Fetches the tree-sitter grammars cox compiles into `:syntax`.

A grammar is generated C (`parser.c`, often a hand-written `scanner.c`) that no package manager ships for
Kotlin/Native, so the sources are downloaded at the commit pinned in `data/grammars.json` and every file is
checked against the SHA-256 recorded there. Nothing is committed: the files land in a build directory.

    grammars.py fetch --out <dir>   download what is missing or differs, verify, write <dir>/<name>/<path>
    grammars.py check --out <dir>   exit 1 unless every pinned file is in <dir> with the pinned hash
    grammars.py lock                resolve each tag to its commit and rewrite the pinned hashes

Standard library only.
"""

from __future__ import annotations

import argparse
import hashlib
import io
import json
import pathlib
import sys
import tarfile
import urllib.request
from collections.abc import Callable

ROOT = pathlib.Path(__file__).resolve().parent.parent
PINS = ROOT / "data" / "grammars.json"
ARCHIVE_URL = "https://codeload.github.com/{repo}/tar.gz/{commit}"
COMMIT_URL = "https://api.github.com/repos/{repo}/commits/{tag}"
TIMEOUT_SECONDS = 120

Download = Callable[[str], bytes]


class GrammarError(Exception):
    """A pin that cannot be honoured: a missing file, a hash that differs, a path that leaves its directory."""


def sha256(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def download(url: str) -> bytes:
    with urllib.request.urlopen(url, timeout=TIMEOUT_SECONDS) as response:  # noqa: S310 - fixed https hosts
        return response.read()


def load_pins(path: pathlib.Path = PINS) -> dict:
    return json.loads(path.read_text(encoding="utf-8"))


def checked_path(path: str) -> pathlib.PurePosixPath:
    """A pinned path as written, refused when it could land outside the grammar's own directory."""
    pure = pathlib.PurePosixPath(path)
    if pure.is_absolute() or ".." in pure.parts or not pure.parts:
        raise GrammarError(f"unsafe path in the pins: {path!r}")
    return pure


def members(archive: bytes, wanted: list[str]) -> dict[str, bytes]:
    """The wanted files of a GitHub source archive, whose entries all sit under one top directory."""
    found: dict[str, bytes] = {}
    with tarfile.open(fileobj=io.BytesIO(archive), mode="r:gz") as tar:
        for member in tar:
            if not member.isfile():
                continue
            _, _, inner = member.name.partition("/")
            if inner in wanted:
                handle = tar.extractfile(member)
                if handle is not None:
                    found[inner] = handle.read()
    return found


def verified(entry: dict, archive: bytes) -> dict[str, bytes]:
    """The pinned files of one grammar out of its archive; raises unless each is there with its pinned hash."""
    files: dict[str, str] = entry["files"]
    found = members(archive, list(files))
    for path, pinned in files.items():
        checked_path(path)
        if path not in found:
            raise GrammarError(f"{entry['name']}: {path} is not in {entry['repo']}@{entry['commit']}")
        actual = sha256(found[path])
        if actual != pinned:
            raise GrammarError(f"{entry['name']}: {path} has sha256 {actual}, the pin says {pinned}")
    return found


def is_current(entry: dict, out: pathlib.Path) -> bool:
    """Whether every pinned file of the grammar is already in `out` with the pinned hash."""
    for path, pinned in entry["files"].items():
        target = out / entry["name"] / checked_path(path)
        if not target.is_file() or sha256(target.read_bytes()) != pinned:
            return False
    return True


def fetch(pins: dict, out: pathlib.Path, get: Download = download) -> list[str]:
    """Brings `out` in line with the pins; returns the names of the grammars that were downloaded."""
    fetched = []
    for entry in pins["grammars"]:
        if is_current(entry, out):
            continue
        archive = get(ARCHIVE_URL.format(repo=entry["repo"], commit=entry["commit"]))
        for path, data in verified(entry, archive).items():
            target = out / entry["name"] / checked_path(path)
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_bytes(data)
        fetched.append(entry["name"])
    return fetched


def stale(pins: dict, out: pathlib.Path) -> list[str]:
    return [entry["name"] for entry in pins["grammars"] if not is_current(entry, out)]


def lock(pins: dict, get: Download = download) -> dict:
    """The pins with each tag resolved to its commit and each listed file's hash taken from that commit."""
    locked = []
    for entry in pins["grammars"]:
        commit = json.loads(get(COMMIT_URL.format(repo=entry["repo"], tag=entry["tag"])))["sha"]
        archive = get(ARCHIVE_URL.format(repo=entry["repo"], commit=commit))
        found = members(archive, list(entry["files"]))
        missing = sorted(set(entry["files"]) - set(found))
        if missing:
            raise GrammarError(f"{entry['name']}: {', '.join(missing)} not in {entry['repo']}@{entry['tag']}")
        files = {path: sha256(found[path]) for path in sorted(entry["files"])}
        locked.append({**entry, "commit": commit, "files": files})
    return {**pins, "grammars": locked}


def render(pins: dict) -> str:
    return json.dumps(pins, indent=2) + "\n"


def main(argv: list[str]) -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    commands = parser.add_subparsers(dest="command", required=True)
    for name in ("fetch", "check"):
        commands.add_parser(name).add_argument("--out", type=pathlib.Path, required=True)
    commands.add_parser("lock")
    args = parser.parse_args(argv)
    pins = load_pins()
    try:
        if args.command == "fetch":
            for name in fetch(pins, args.out):
                print(f"fetched {name}")
        elif args.command == "check":
            behind = stale(pins, args.out)
            if behind:
                print(f"not fetched or changed: {', '.join(behind)}", file=sys.stderr)
                return 1
        else:
            PINS.write_text(render(lock(pins)), encoding="utf-8")
    except GrammarError as error:
        print(f"grammars: {error}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
