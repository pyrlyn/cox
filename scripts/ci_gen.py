"""Generate .github/workflows/*.yml from the CUE package in ci/.

    mise run ci:gen     write the workflows
    mise run ci:check   fail when a workflow differs from what CUE produces

The workflows are `workflows.<name>` in ci/*.cue; each becomes .github/workflows/<name>.yml.
Standard library only. `cue` comes from mise.toml.
"""

from __future__ import annotations

import argparse
import difflib
import json
import subprocess
import sys
from collections.abc import Callable
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
CUE_PACKAGE = "./ci"
WORKFLOW_DIR = Path(".github/workflows")
HEADER = "# Generated from ci/*.cue by `mise run ci:gen`. Do not edit; `mise run ci:check` fails on drift.\n"

# Exports one CUE expression of the package in the given output format and returns the text.
Exporter = Callable[[str, str], str]


def cue_export(expression: str, out: str) -> str:
    result = subprocess.run(
        ["cue", "export", CUE_PACKAGE, "--expression", expression, "--out", out],
        cwd=ROOT,
        capture_output=True,
        text=True,
        check=False,
    )
    if result.returncode != 0:
        raise SystemExit(f"cue export {expression} failed:\n{result.stderr}")
    return result.stdout


def render(export: Exporter) -> dict[str, str]:
    """Returns the expected content of every workflow file, keyed by file name."""
    names = sorted(json.loads(export("workflows", "json")))
    # Indexed, not `workflows.<name>`: a file name may hold a `-`, which CUE would read as a minus.
    return {f"{name}.yml": HEADER + export(f'workflows["{name}"]', "yaml") for name in names}


def existing(directory: Path) -> dict[str, str]:
    """Reads the workflow files on disk; a missing directory is no files."""
    if not directory.is_dir():
        return {}
    return {path.name: path.read_text(encoding="utf-8") for path in sorted(directory.glob("*.yml"))}


def drift(expected: dict[str, str], actual: dict[str, str]) -> list[str]:
    """Returns one unified diff (or note) per file that is missing, stale or not generated from CUE."""
    problems = []
    for name in sorted(expected.keys() | actual.keys()):
        if name not in expected:
            problems.append(f"{WORKFLOW_DIR / name}: not generated from ci/*.cue; remove it or add it there\n")
        elif actual.get(name) != expected[name]:
            diff = difflib.unified_diff(
                actual.get(name, "").splitlines(keepends=True),
                expected[name].splitlines(keepends=True),
                fromfile=f"{WORKFLOW_DIR / name} (on disk)",
                tofile=f"{WORKFLOW_DIR / name} (from ci/*.cue)",
            )
            problems.append("".join(diff))
    return problems


def write(expected: dict[str, str], directory: Path) -> list[str]:
    """Writes every workflow and removes stale generated ones; returns the names it changed."""
    directory.mkdir(parents=True, exist_ok=True)
    actual = existing(directory)
    changed = []
    for name, content in expected.items():
        if actual.get(name) != content:
            (directory / name).write_text(content, encoding="utf-8")
            changed.append(name)
    for name, content in actual.items():
        # A hand-written workflow is left alone here and reported by --check instead.
        if name not in expected and content.startswith(HEADER):
            (directory / name).unlink()
            changed.append(name)
    return changed


def main(argv: list[str]) -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--check", action="store_true", help="report drift instead of writing")
    arguments = parser.parse_args(argv)

    expected = render(cue_export)
    directory = ROOT / WORKFLOW_DIR
    if not arguments.check:
        for name in write(expected, directory):
            print(f"updated {WORKFLOW_DIR / name}")
        return 0

    problems = drift(expected, existing(directory))
    for problem in problems:
        sys.stderr.write(problem)
    if problems:
        sys.stderr.write("\nCI workflows are out of date. Run: mise run ci:gen\n")
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))
