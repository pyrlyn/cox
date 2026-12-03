"""Bring test fixtures over from the archive and keep their JSON twins in step.

    mise run fixtures:import -- <archive checkout>   copy the listed files from the archive, then regenerate
    mise run fixtures:gen                            rewrite every <name>.json from its <name>.toml
    mise run fixtures:check                          fail when a .json differs from its .toml

The archive (pyrlyn-archive/cox at 1e4aa23) wrote scripted-provider scenarios as TOML. cox has no TOML parser
until the config work of K5, so every scenario also exists as JSON, generated here and never edited by hand. The
TOML stays the source, byte for byte as the archive had it. The token-count requests are JSON already and are
copied as they are.
Standard library only.
"""

from __future__ import annotations

import argparse
import json
import shutil
import sys
import tomllib
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent

# Where the archive kept the core loop's scenarios and their recorded event streams.
ARCHIVE_SCENARIOS = Path("crates/cox-core/tests/scenarios")
SCENARIOS = Path("fixtures/scenarios")

# Scenarios the rewrite runs so far; a milestone adds the ones it makes pass.
SCENARIO_NAMES = (
    "allow_for_session",
    "ask_then_approve",
    "ask_then_deny",
    "interrupt",
    "max_turns",
    "one_tool",
    "provider_error",
    "revoke_grant",
    "text_only",
    "three_parallel",
)
# The archive recorded an event stream for these; the others are checked by assertions only.
SNAPSHOT_NAMES = (
    "ask_then_approve",
    "ask_then_deny",
    "interrupt",
    "max_turns",
    "one_tool",
    "provider_error",
    "text_only",
    "three_parallel",
)
SNAPSHOT_SUFFIX = ".events.snap"

# Requests with a token count beside them: what the byte-count estimate is tuned against.
ARCHIVE_COUNT_TOKENS = Path("fixtures/count_tokens")
COUNT_TOKENS = Path("fixtures/count_tokens")
COUNT_TOKENS_NAMES = (
    "01_short_text",
    "02_long_code",
    "03_tool_schemas",
    "04_tool_results",
    "05_unicode",
)


def to_json(toml_text: str) -> str:
    """Returns the JSON twin of one TOML scenario."""
    return json.dumps(tomllib.loads(toml_text), indent=2, ensure_ascii=False) + "\n"


def expected(directory: Path) -> dict[str, str]:
    """Returns the content every generated .json must have, keyed by file name."""
    return {
        path.with_suffix(".json").name: to_json(path.read_text(encoding="utf-8"))
        for path in sorted(directory.glob("*.toml"))
    }


def drift(directory: Path) -> list[str]:
    """Returns one line per .json that is missing, stale or has no .toml behind it."""
    wanted = expected(directory)
    actual = {path.name: path.read_text(encoding="utf-8") for path in sorted(directory.glob("*.json"))}
    problems = []
    for name in sorted(wanted.keys() | actual.keys()):
        if name not in wanted:
            problems.append(f"{name}: no .toml to generate it from")
        elif name not in actual:
            problems.append(f"{name}: missing")
        elif actual[name] != wanted[name]:
            problems.append(f"{name}: differs from its .toml")
    return problems


def generate(directory: Path) -> list[str]:
    """Writes every .json that is missing or stale; returns the names it wrote."""
    changed = []
    for name, content in expected(directory).items():
        target = directory / name
        if not target.is_file() or target.read_text(encoding="utf-8") != content:
            target.write_text(content, encoding="utf-8")
            changed.append(name)
    return changed


def copy_listed(source: Path, directory: Path, names: list[str]) -> list[str]:
    """Copies the named files byte for byte; stops before copying anything when one is missing."""
    missing = [name for name in names if not (source / name).is_file()]
    if missing:
        raise SystemExit(f"not in {source}: {', '.join(missing)}")
    directory.mkdir(parents=True, exist_ok=True)
    for name in names:
        shutil.copyfile(source / name, directory / name)
    return names


def import_from(archive: Path, directory: Path) -> list[str]:
    """Copies the listed scenarios and snapshots out of an archive checkout; returns the names it copied."""
    names = [f"{name}.toml" for name in SCENARIO_NAMES] + [f"{name}{SNAPSHOT_SUFFIX}" for name in SNAPSHOT_NAMES]
    return copy_listed(archive / ARCHIVE_SCENARIOS, directory, names)


def import_count_tokens(archive: Path, directory: Path) -> list[str]:
    """Copies the listed token-count requests out of an archive checkout; returns the names it copied."""
    return copy_listed(archive / ARCHIVE_COUNT_TOKENS, directory, [f"{name}.json" for name in COUNT_TOKENS_NAMES])


def main(argv: list[str]) -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--check", action="store_true", help="report drift instead of writing")
    parser.add_argument("--archive", type=Path, help="a checkout of the archive to copy the fixtures from")
    arguments = parser.parse_args(argv)
    directory = ROOT / SCENARIOS

    if arguments.check:
        problems = drift(directory)
        for problem in problems:
            sys.stderr.write(f"{SCENARIOS / problem}\n")
        if problems:
            sys.stderr.write("\nScenario JSON is out of date. Run: mise run fixtures:gen\n")
            return 1
        return 0

    if arguments.archive is not None:
        for name in import_from(arguments.archive, directory):
            print(f"copied {SCENARIOS / name}")
        for name in import_count_tokens(arguments.archive, ROOT / COUNT_TOKENS):
            print(f"copied {COUNT_TOKENS / name}")
    for name in generate(directory):
        print(f"updated {SCENARIOS / name}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))
