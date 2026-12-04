#!/usr/bin/env python3
"""Checks out the pyrlyn builds cox includes (`includeBuild`) at the commits pinned in `data/shared-builds.json`.

The pyrlyn libraries are not published anywhere, so Gradle builds them from source. Each repository is fetched with
git at its pinned commit, which git itself verifies, into a build directory: the same sources on every machine and in
CI, and nothing of them committed here. `settings.gradle.kts` runs `fetch` before it includes the builds.

    shared_builds.py fetch --out <dir>   bring <dir>/<name> to its pinned commit, fetching what is missing
    shared_builds.py check --out <dir>   exit 1 unless every build is checked out at its pin with no local change

Standard library only.
"""

from __future__ import annotations

import argparse
import json
import pathlib
import re
import subprocess
import sys
from collections.abc import Callable

ROOT = pathlib.Path(__file__).resolve().parent.parent
PINS = ROOT / "data" / "shared-builds.json"
REPO_URL = "https://github.com/{repo}"
COMMIT = re.compile(r"[0-9a-f]{40}")
REPO = re.compile(r"[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+")
NAME = re.compile(r"[a-z0-9][a-z0-9-]*")

Git = Callable[[list[str], pathlib.Path], str]


class SharedBuildError(Exception):
    """A pin that cannot be honoured: a malformed entry, a checkout with local changes, a commit git did not give."""


def git(args: list[str], cwd: pathlib.Path) -> str:
    # fsmonitor would leave a daemon behind in a throwaway checkout.
    command = ["git", "-c", "core.fsmonitor=false", "-c", "advice.detachedHead=false", *args]
    done = subprocess.run(command, cwd=cwd, capture_output=True, text=True, check=False)  # noqa: S603 - fixed argv
    if done.returncode != 0:
        raise SharedBuildError(f"git {' '.join(args)} in {cwd}: {done.stderr.strip()}")
    return done.stdout


def load_pins(path: pathlib.Path = PINS) -> dict:
    return json.loads(path.read_text(encoding="utf-8"))


def validated(entry: dict) -> dict:
    """The entry, refused when a field could point the checkout or the fetch somewhere else."""
    if not NAME.fullmatch(str(entry.get("name", ""))):
        raise SharedBuildError(f"bad build name: {entry.get('name')!r}")
    if not REPO.fullmatch(str(entry.get("repo", ""))) or ".." in entry["repo"]:
        raise SharedBuildError(f"{entry['name']}: bad repository: {entry.get('repo')!r}")
    if not COMMIT.fullmatch(str(entry.get("commit", ""))):
        raise SharedBuildError(f"{entry['name']}: the pin must be a full commit id: {entry.get('commit')!r}")
    for include in entry.get("include", []):
        pure = pathlib.PurePosixPath(include)
        # "." is the repository's own root build; any other path without parts is a typo.
        if pure.is_absolute() or ".." in pure.parts or (not pure.parts and include != "."):
            raise SharedBuildError(f"{entry['name']}: unsafe include: {include!r}")
    return entry


def is_current(entry: dict, out: pathlib.Path, run: Git = git) -> bool:
    """Whether `out/<name>` is a checkout of the pinned commit with no local change."""
    target = out / entry["name"]
    if not (target / ".git").is_dir():
        return False
    return run(["rev-parse", "HEAD"], target).strip() == entry["commit"] and not run(["status", "--porcelain"], target)


def fetch(pins: dict, out: pathlib.Path, run: Git = git) -> list[str]:
    """Brings every build in `out` to its pin; returns the names of the builds that were fetched."""
    fetched = []
    for entry in map(validated, pins["builds"]):
        if is_current(entry, out, run):
            continue
        target = out / entry["name"]
        if (target / ".git").is_dir():
            # Someone may be editing the shared sources here; a checkout would throw their work away.
            if run(["status", "--porcelain"], target):
                raise SharedBuildError(f"{target} has local changes; commit or discard them, or move the pin")
        elif target.exists() and any(target.iterdir()):
            raise SharedBuildError(f"{target} exists and is not a git checkout; remove it")
        else:
            target.mkdir(parents=True, exist_ok=True)
            run(["init", "--quiet"], target)
        run(["fetch", "--quiet", "--depth", "1", REPO_URL.format(repo=entry["repo"]), entry["commit"]], target)
        run(["checkout", "--quiet", "--detach", "FETCH_HEAD"], target)
        head = run(["rev-parse", "HEAD"], target).strip()
        if head != entry["commit"]:
            raise SharedBuildError(f"{entry['name']}: checked out {head}, the pin says {entry['commit']}")
        fetched.append(entry["name"])
    return fetched


def stale(pins: dict, out: pathlib.Path, run: Git = git) -> list[str]:
    return [entry["name"] for entry in map(validated, pins["builds"]) if not is_current(entry, out, run)]


def main(argv: list[str]) -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    commands = parser.add_subparsers(dest="command", required=True)
    for name in ("fetch", "check"):
        commands.add_parser(name).add_argument("--out", type=pathlib.Path, required=True)
    args = parser.parse_args(argv)
    pins = load_pins()
    try:
        if args.command == "fetch":
            for name in fetch(pins, args.out):
                print(f"fetched {name}", file=sys.stderr)
        else:
            behind = stale(pins, args.out)
            if behind:
                print(f"not at the pin: {', '.join(behind)}", file=sys.stderr)
                return 1
    except SharedBuildError as error:
        print(f"shared builds: {error}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
