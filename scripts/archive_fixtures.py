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

# cox's own cases of `cox run`, written here by hand beside the archive's in fixtures/cmd.
RUN_CASES = Path("fixtures/run")

# Directories whose TOML files each have a generated JSON twin: the scenarios, the shipped default config, which
# `:config` reads on every target, the JVM test bed included, where no TOML parser runs, the built-in colour
# themes `:render` offers there too, and the `cox run` cases the JVM tests hold.
THEMES = Path("data/themes")
TWINS = (SCENARIOS, Path("data/config"), THEMES, RUN_CASES)

# Scenarios the rewrite runs so far; a milestone adds the ones it makes pass.
SCENARIO_NAMES = (
    "allow_for_session",
    "ask_then_approve",
    "ask_then_deny",
    "big_tool_output",
    "checkpoint_edit",
    "checkpoint_parallel_unknown",
    "checkpoint_shell",
    "interrupt",
    "max_turns",
    "one_tool",
    "provider_error",
    "revoke_grant",
    "rewind_two",
    "text_only",
    "three_parallel",
)
# The archive recorded an event stream for these; the others are checked by assertions only.
SNAPSHOT_NAMES = (
    "ask_then_approve",
    "ask_then_deny",
    "big_tool_output",
    "interrupt",
    "max_turns",
    "one_tool",
    "provider_error",
    "text_only",
    "three_parallel",
)
SNAPSHOT_SUFFIX = ".events.snap"

# The plugin contract's two JSON Schemas, which the archive generated from its Rust types and pinned with drift
# tests. `:plugin-api` embeds both in its tests and holds its Kotlin types to them.
PLUGIN_SCHEMAS = Path("data/plugin-schema")
PLUGIN_SCHEMA_NAMES = ("plugin.schema.json", "plugin-abi.schema.json")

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

# What the provider wires are held to: recorded SSE answers, and the request bodies and event lists the archive's
# own tests recorded for them. Each row is (directory in the archive, directory here, file names).
ANTHROPIC_SNAPSHOT = "cox_provider_anthropic__{}.snap"
OPENAI_SNAPSHOT = "cox_provider_openai__{}.snap"
WIRE_COPIES: tuple[tuple[Path, Path, tuple[str, ...]], ...] = (
    (
        Path("fixtures/anthropic"),
        Path("fixtures/anthropic"),
        (
            "live_tool_use.sse",
            "max_tokens.sse",
            "one_tool_call.sse",
            "parallel_tool_calls.sse",
            "refusal.sse",
            "text_only.sse",
        ),
    ),
    (
        Path("crates/cox-provider-anthropic/src/snapshots"),
        Path("fixtures/anthropic-snapshots"),
        tuple(
            ANTHROPIC_SNAPSHOT.format(name)
            for name in (
                "request__tests__anthropic_request_after_compaction",
                "request__tests__anthropic_request_parallel_tool_results",
                "request__tests__anthropic_request_plain_text",
                "request__tests__anthropic_request_user_image",
                "stream__tests__anthropic_stream_max_tokens",
                "stream__tests__anthropic_stream_one_tool_call",
                "stream__tests__anthropic_stream_parallel_tool_calls",
                "stream__tests__anthropic_stream_refusal",
                "stream__tests__anthropic_stream_text_only",
            )
        ),
    ),
    (
        Path("fixtures/openai-chat"),
        Path("fixtures/openai-chat"),
        (
            "gemini-tool-signature.sse",
            "one_tool_call.sse",
            "parallel_tool_calls.sse",
            "reasoning.sse",
            "text_only.sse",
        ),
    ),
    (
        Path("fixtures/openai-responses"),
        Path("fixtures/openai-responses"),
        ("one_tool_call.sse", "parallel_tool_calls.sse", "text_only.sse"),
    ),
    (
        Path("crates/cox-provider-openai/src/snapshots"),
        Path("fixtures/openai-snapshots"),
        tuple(
            OPENAI_SNAPSHOT.format(name)
            for name in (
                "chat__tests__chat_request_plain_text",
                "chat__tests__chat_request_replays_signature_on_its_tool_call",
                "chat__tests__chat_request_tool_roundtrip",
                "chat__tests__chat_stream_one_tool_call",
                "chat__tests__chat_stream_parallel_tool_calls",
                "chat__tests__chat_stream_text_only",
                "responses__tests__responses_request_parallel_tool_calls",
                "responses__tests__responses_request_plain_text",
                "responses__tests__responses_request_pointer_and_compaction_summary",
                "responses__tests__responses_request_user_image",
                "responses__tests__responses_stream_one_tool_call",
                "responses__tests__responses_stream_parallel_tool_calls",
                "responses__tests__responses_stream_text_only",
            )
        ),
    ),
    (Path("fixtures/lmstudio"), Path("fixtures/lmstudio"), ("models.json",)),
    # What an external ACP agent reports for one prompt, and the event stream the archive's fold made of it.
    (Path("crates/cox-acp/tests/fixtures"), Path("fixtures/acp"), ("acp_updates.jsonl",)),
    # Cursor's Cloud Agents answers as the archive's client was tested against: `:cloud-agents` reads the same ones.
    (
        Path("crates/cox-cursor-cloud/tests/fixtures"),
        Path("fixtures/cloud-agents"),
        ("create_agent_response.json", "get_run_finished.json", "stream_events.json", "usage.json"),
    ),
    # One whole recorded run, create to usage, that the archive's offline end-to-end test served: the session's
    # cloud driver is held to it.
    (
        Path("crates/cox/tests/fixtures/cursor-cloud"),
        Path("fixtures/cloud-agents-run"),
        ("create_agent.json", "stream.sse", "usage.json"),
    ),
    # The golden event stream the archive's cell snapshots replay: `:tui` replays it to draw the same cells.
    (Path("fixtures/events"), Path("fixtures/tui-events"), ("transcript.jsonl",)),
    # `cox --plain` on a scripted turn under a terminal, as the screen reader hears it: `:cli` drives the same turn.
    (Path("crates/cox/tests/it/snapshots"), Path("fixtures/plain"), ("it__plain__plain_transcript.snap",)),
    (
        Path("crates/cox-acp/src/snapshots"),
        Path("fixtures/acp-snapshots"),
        ("cox_acp__client_events__tests__acp_updates_fold_into_events_snapshot.snap",),
    ),
    # The shipped defaults and the schema every config layer is checked against. `:config` embeds both: the
    # schema is the archive's own rendering of its config types, so the rewrite checks a file the way it did.
    (Path("config"), Path("data/config"), ("default.toml",)),
    (Path("docs"), Path("data/config-schema"), ("config.jsonschema",)),
    (Path("docs"), PLUGIN_SCHEMAS, PLUGIN_SCHEMA_NAMES),
    # The terminal UI's built-in colour themes: `:render` embeds each one's TOML, which a theme edit starts from,
    # and reads its JSON twin.
    (
        Path("crates/cox-render/assets/themes"),
        THEMES,
        tuple(
            f"{name}.toml"
            for name in ("cox-dark", "cox-dark-daltonized", "cox-light", "cox-light-daltonized", "system")
        ),
    ),
)


# Golden corpora copied whole, because a case is a directory tree: (directory in the archive, directory here).
# fixtures/v4a holds, per case, a patch, the tree before it and the tree it must produce; fixtures/outline the
# source files whose outlines `read` is held to; fixtures/cmd the archive's trycmd cases of `cox run -p`, each a
# TOML file and, for a case that runs in a copied folder, the folder before (`.in`) and after (`.out`) the run.
TREE_COPIES: tuple[tuple[Path, Path], ...] = (
    (Path("fixtures/v4a"), Path("fixtures/v4a")),
    (Path("fixtures/outline"), Path("fixtures/outline")),
    (Path("crates/cox/tests/cmd"), Path("fixtures/cmd")),
    # The terminal UI's insta snapshots, every screen state the archive drew: K6 holds `:tui` to each of them.
    (Path("crates/cox-tui/src/snapshots"), Path("fixtures/tui/unit")),
    (Path("crates/cox-tui/tests/it/snapshots"), Path("fixtures/tui/it")),
    (Path("crates/cox-tui/tests/snapshots"), Path("fixtures/tui/screens")),
    # The extension files `:ext` reads: instruction, skill, command, agent and Claude Code settings samples, the
    # instruction block the archive rendered from them, and the two subagent presets it shipped in the binary.
    (Path("crates/cox-ext/tests/fixtures"), Path("fixtures/ext")),
    (Path("crates/cox-ext/tests/it/snapshots"), Path("fixtures/ext-snapshots")),
    (Path("crates/cox-ext/agents"), Path("data/agents")),
    # `/plugin new`'s package templates, one folder per guest language: `:plugin-host` embeds them.
    (Path("plugins/templates"), Path("data/plugin-templates")),
    # Five written sessions and the small workspace their tools read: what `mise run bench:context` replays.
    (Path("evals/token/sessions"), Path("fixtures/token/sessions")),
    (Path("evals/token/workspace"), Path("fixtures/token/workspace")),
)

# How a trycmd case names a scenario of the core loop: relative to the case's folder in the archive's tree.
CMD_SCENARIO_PREFIX = "../../../cox-core/tests/scenarios/"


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


def import_trees(archive: Path, root: Path) -> list[str]:
    """Replaces each listed directory with the archive's; returns the paths it wrote, relative to [root]."""
    missing = [str(source) for source, _ in TREE_COPIES if not (archive / source).is_dir()]
    if missing:
        raise SystemExit(f"not in {archive}: {', '.join(missing)}")
    copied = []
    for source, target in TREE_COPIES:
        # A file the archive no longer has must not survive here, so the old copy goes first.
        shutil.rmtree(root / target, ignore_errors=True)
        shutil.copytree(archive / source, root / target)
        copied += sorted(str(path.relative_to(root)) for path in (root / target).rglob("*") if path.is_file())
    return copied


def import_wires(archive: Path, root: Path) -> list[str]:
    """Copies the wire fixtures out of an archive checkout; returns the paths it wrote, relative to [root]."""
    copied = []
    for source, target, names in WIRE_COPIES:
        copied += [str(target / name) for name in copy_listed(archive / source, root / target, list(names))]
    return copied


def main(argv: list[str]) -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--check", action="store_true", help="report drift instead of writing")
    parser.add_argument("--archive", type=Path, help="a checkout of the archive to copy the fixtures from")
    arguments = parser.parse_args(argv)

    if arguments.check:
        problems = [twins / problem for twins in TWINS for problem in drift(ROOT / twins)]
        for problem in problems:
            sys.stderr.write(f"{problem}\n")
        if problems:
            sys.stderr.write("\nGenerated JSON is out of date. Run: mise run fixtures:gen\n")
            return 1
        return 0

    if arguments.archive is not None:
        for name in import_from(arguments.archive, ROOT / SCENARIOS):
            print(f"copied {SCENARIOS / name}")
        for name in import_count_tokens(arguments.archive, ROOT / COUNT_TOKENS):
            print(f"copied {COUNT_TOKENS / name}")
        for path in import_wires(arguments.archive, ROOT) + import_trees(arguments.archive, ROOT):
            print(f"copied {path}")
    for twins in TWINS:
        for name in generate(ROOT / twins):
            print(f"updated {twins / name}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))
