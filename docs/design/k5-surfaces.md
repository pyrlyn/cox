# K5 Surfaces

K5 puts cox in front of people and programs: the command line, `cox run -p`, MCP, ACP, the app server and run
targets. The exit check is in [plan.md](../plan.md): output fixtures for `run -p`, and ACP and MCP conformance
tests. This page records how the port is built and where it differs from the archive. It grows with each pull
request of the milestone.

## Slices

| Slice | What | State |
|---|---|---|
| K5a | `:config` and the command line on the kit's clap port: `cox config show/get/set/path`, global flags as the flag layer | This pull request |
| K5b | `:session` (assembly) and `cox run -p` with text, json, stream-json and `--json-schema`; the archive's `run_*` fixtures | Next |
| K5c | `:target`: run targets over ssh, Docker, Lima and Colima | Ported on its own branch |
| K5d | `:mcp`: MCP client and server | Being ported |
| K5e | `:acp`, `:serve` (app server), `doctor`, `sessions`, completions ([#88](https://github.com/pyrlyn/cox/issues/88)) | After K5b |

## `:config`

`:config` owns the layering the archive did with figment: defaults < user < project < the Claude Code import <
`COX_*` variables < flags. A layer is a JSON tree; tables merge key by key and every other value replaces the one
below it, arrays included (figment's `merge`). The Claude Code import is joined instead (figment's `adjoin`): it adds
rules and hooks and changes nothing a `.cox` layer chose.

- **The archive's schema is the one validator.** `docs/config.jsonschema` was generated in the archive from its
  config types. `scripts/archive_fixtures.py` vendors it as `data/config-schema/config.jsonschema` and the shipped
  `config/default.toml` as `data/config/default.toml` with a generated JSON twin, and both are compiled in. Every
  layer is checked against the schema, so an unknown key, a wrong type, an unknown enum value or a number out of
  range fails with its dotted key, also in the sections `:protocol` does not model yet. The schema's defaults are
  the base layer, which is what serde's defaults were.
- **The guard list works on trees.** What a project layer may not set or widen (budgets, permissions, the sandbox,
  every table that names a program, a host or a provider endpoint) is compared between the tree with the project
  layer and the tree without it, and reverted. Each revert is a `GuardViolation` with the archive's reason text;
  the command line prints it as the archive did.
- **Provenance** is the layer that last set a key. A key the guard list reverted reports the layer its effective
  value came from.
- **TOML.** Files are read with `pyrlyn-kit:toml` and edited with `pyrlyn-kit:toml-aot`, which keeps every line it
  does not touch. `cox config set` and the allow-rule append check the edited file against the schema before it
  replaces the old one, so a refused value never reaches the disk. The append runs at an approval prompt and holds a
  lock on a sibling file (`kit:fs`), then writes through a temp file and a rename.

### Differences from the archive

- `sandbox.mode`'s `reverted_to` prints the value as written (`workspace-write`); the archive printed the Rust
  variant (`workspacewrite`).
- An MCP or LSP server table is compared as written, not after the defaults are filled in, so `sandbox = true`
  written out differs from leaving it out. Both are guarded either way.
- `cox config show` lists the effective tree, which carries every key of the schema. The archive serialized its
  config types; the set of keys is the same.
- `cox config set` and `path` use the home of the line (`--home`, else `COX_HOME`, else `~/.cox`). The archive's
  `set` ignored `--home`.
- `set_json_in`, the desktop's typed `set`, is not ported: it comes with the app server.
- The `.claude/settings.json` reader is `:ext` (K7). `loadConfigFiles` takes it as a function that reads nothing
  until then.
- `.env` and `.env.local` are not read yet.

### Edits in one process take turns

kotlinx-io's `Path.parent` calls Apple's `dirname`, which shares one buffer between threads
([Kotlin/kotlinx-io#559](https://github.com/Kotlin/kotlinx-io/issues/559), open in 0.9.3, the latest release). Two
threads that take a parent at once can get a path with a NUL byte in it; the kit's `fs` takes parents internally.
The archive's test that appends from eight threads found it. Config edits now run one at a time in a process; the
file lock still orders processes. The same race can hit any code that takes `Path.parent` on two threads at once on
macOS, which a session with parallel tools does. Fixing it belongs in kotlinx-io or in a thread-safe helper the kit
and cox use instead; this is an open question for Ivan.

## The command line

`:cli` declares the archive's clap tree with `pyrlyn-kit:cli`, which answers help, version lines and usage errors as
clap 4.6 does. The commands join the tree as they are ported. The kit lacks two clap features the archive used:

- an option whose value is optional (`cox stats --project [SLUG]`): a bare `--project` is given an empty value on
  the raw line, which means every project;
- a counted flag (`-vv`): the count is taken from the raw line.

The config loads before every command, as in the archive, and the global flags are its flag layer. Each long flag
maps to the config key it overrides (`FLAG_KEYS`); a test checks that every flag has one. An error prints as the
archive's `anyhow` main printed it: `Error: <message>` on standard error and exit code 1. A bare `cox` prints the
help until the terminal UI exists (K6); `cox <prompt>` says the UI is not built yet.

## `cox sessions`

Ported whole from the archive's `sessions.rs`: the list (a fork or handoff indented under its parent, the `⧉` mark for
a linked worktree), `--grep` through the rollout index with its hits, `--limit`, `--json`, and `cox sessions <ID>` with
the per-`(provider, model, effort)` table. It reads the store only, so nothing in it waits on a running session, the
terminal UI or an unported crate. Nothing of the archive's `sessions` is left out.

Differences from the archive:

- `--limit` is read with the kit's `Size` kind and then held between 1 and `Int.MAX_VALUE / 5`; the archive clamped
  only the bottom, and a limit past that product overflows the grep's hit count here.
- A session's age and duration read the timestamp prefix with the standard library's `Instant.parse` instead of the
  archive's hand-written days-from-civil; both ignore a fraction or zone suffix.
- A `.git` file that cannot be read (permissions) counts as no worktree, as the archive's `is_ok_and` did.
- `--json` doubles print as Kotlin prints them (`1.0E-4`), where serde wrote `0.0001`; `cox stats` has the same gap.
