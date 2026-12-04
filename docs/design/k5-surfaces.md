# K5 Surfaces

K5 puts cox in front of people and programs: the command line, `cox run -p`, MCP, ACP, the app server and run
targets. The exit check is in [plan.md](../plan.md): output fixtures for `run -p`, and ACP and MCP conformance
tests. This page records how the port is built and where it differs from the archive. It grows with each pull
request of the milestone.

## Slices

| Slice | What | State |
|---|---|---|
| K5a | `:config` and the command line on the kit's clap port: `cox config show/get/set/path`, global flags as the flag layer | This pull request |
| K5b | `:session` (assembly) and `cox run -p` with text, json, stream-json and `--json-schema`; the archive's `run_*` fixtures | Done on `k5b-run` |
| K5c | `:target`: run targets over ssh, Docker, Lima and Colima | Ported on its own branch |
| K5d | `:mcp`: MCP client and server | Being ported |
| K5e | `:jsonrpc`, `:acp` and `cox acp` | Ported on `k5c-acp` ([below](#acp-and-cox-acp)) |
| K5f | `:serve` (app server), `doctor`, `sessions`, completions ([#88](https://github.com/pyrlyn/cox/issues/88)) | After K5b |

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

## `:session` and `cox run -p` (K5b)

`:session` is the archive's `cox-session` for what a headless turn needs: `openSession` takes the effective config,
the places (working directory, cox home, the user's home, the git checkout) and a `Machine`, and gives back the
open session with its store and session lock. The machine is every part of the host a session uses: the HTTP
transport, the parser, the sandbox probe, confined files and the shell. The platform builds the real one
(`hostMachine`: POSIX on macOS and Linux; on Windows no files and no shell until #126); tests hand in fakes, so no
test of the assembly touches the disk outside its scratch home, a shell or the network. In order, it:

- fills an empty `core.workspace_roots` with the git checkout of the working directory, else the directory;
- applies D7: with no sandbox backend `on-failure` becomes `on-request`, and the security notice comes on every
  open; a host with no shell has nothing to confine and says nothing;
- picks the provider `tiers.code` names (Anthropic, LM Studio on the Anthropic wire, OpenAI, and any section by its
  `api`), priced with the built-in table; a test double the surface passes replaces it;
- builds the tools the machine can back, `tool_search` last, and sets `confines` only when commands really run
  under a sandbox backend;
- claims the session lock, keeps checkpoints with git under the cox home, gives the memory tools the project's
  memory, and announces `danger-full-access` as a security notice.

`cox run` folds the event stream as the archive did: the summary keys and their order, the `assistant` alias after
an assistant message's `item_done`, the `result` line last, the exit codes (0 done, 1 error, 2 denied or refused,
3 budget, 4 interrupted), and every event scrubbed of secrets before it is printed. Without `--approve` the policy
is `never` and an ask is denied with `no approver in headless mode`; with another policy, stdin driver lines
(`{"approve":"<call id>"}`, `{"deny":"<call id>","reason":"…"}`) answer, and an ask nobody answers within
`hooks.timeout_s` is denied. `COX_PROVIDER=scripted` reads `COX_SCENARIO` (TOML) from where cox started.

The archive's trycmd cases (`fixtures/cmd`, vendored by `scripts/archive_fixtures.py`) run in `:cli`'s native
tests through `runCli`, in a scratch tree with the archive's layout so their relative scenario paths resolve.
The harness reads `args`, `stdout`, `stderr` (unchecked when absent), `status.code`, `env.add` and `fs.sandbox`
(the run happens in a copy of `<case>.in`, which must end equal to `<case>.out`), and matches `[..]` inside a line
and `...` for any lines. All five pass: `run_text`, `run_json`, `run_bad_format`, `run_stream_json`, `run_denied`.

### Differences from the archive

- `--max-turns` caps the run (`core.max_turns`); the archive parsed it and never applied it.
- `--json-schema <file>` is new: archive card T67.11 was open. The final answer of a cleanly ended run must be JSON
  that matches the schema; one retry turn gets the errors, and a second mismatch exits 1 with the errors on stderr.
  A run that already failed or was denied is not judged. The check is written in `:cli` (`SchemaCheck`) over
  types, `enum`, `const`, objects, arrays, string and number bounds, `pattern`, the combinators and local `$ref`s;
  a schema that uses any other keyword (beside annotations such as `title` and `format`) is refused, so nothing
  the schema forbids passes unchecked. The one Kotlin Multiplatform validator, `io.github.optimumcode:
  json-schema-validator` 0.5.5, was tried and dropped: its `com.doist.x:normalize` dependency links the system
  `libunistring` on Linux (`-lunistring` in its cinterop manifest), which breaks the Linux link and would make the
  Linux binary need that library.
- `--allowed-tools` is parsed and, as in the archive, not applied.
- Not ported yet, so not on the command line: `--loop` and `--max-iterations`, `--image`, `--autonomous`;
  `cox run` without a prompt fails with a message instead of listing sessions to resume (that comes with
  `cox sessions`).
- Not assembled yet: MCP servers, run targets (`--on`), plugins and the ABI provider map, hooks, skills,
  instruction files and the memory index in the system prompt, external and cloud agents, `refine`, `web_fetch`
  (#120) and the docs tools. `COX_PROVIDER=replay` is refused as unsupported until the replay provider is wired.
- Keys come from the environment only: the keyring is not wired into `cox run` yet.
- The architect-mode hint (`pass --mode architect to confirm it`) is not printed: the core has no `core.mode` yet.
- The `--prompt-stdin` refusal does not quote the JSON parser's own message, which differs from serde's.

## `:acp` and `cox acp`

`cox acp` serves the Agent Client Protocol (v1) on stdio for Zed, JetBrains and neovim. It ports the archive's
`crates/cox-acp` server side, `crates/cox/src/acp_cmd.rs` and the `acp` subcommand.

- **No SDK.** The JSON-RPC and the ACP shapes are written by hand. The one Kotlin SDK,
  [agentclientprotocol/kotlin-sdk](https://github.com/agentclientprotocol/kotlin-sdk) v0.35.0 (checked
  2026-12-04), targets jvm, js, wasmJs, iosArm64 and iosSimulatorArm64; its native desktop targets are commented
  out in `buildSrc/src/main/kotlin/acp.multiplatform.gradle.kts`, so it cannot build for macosArm64, linuxX64 or
  mingwX64.
- **`:jsonrpc`.** The peer (requests matched by id, each incoming request in its own coroutine, notifications in
  order, cancellation with a configurable method, every waiter failed when the transport ends), the newline
  framing and process stdio. It is the generalised form of the peer `:mcp` has on `k5m-mcp`, so neither protocol
  depends on the other. `:mcp` moves onto it when the two branches meet.
- **Server** (`AcpServer`): `initialize` (loadSession, image prompts, no MCP transports, no auth methods),
  `authenticate`, `session/new`, `session/load` of a session the server holds, `session/prompt` and
  `session/cancel`. Every cox event becomes the archive's `session/update`s (`updatesFor`): message and thought
  chunks, tool calls with kind, locations and raw input, their output and end, the todo list as a plan, and task
  lifecycles and messages. An approval is `session/request_permission` with allow, allow-always and reject; a
  failed or cancelled answer denies.
- **Client-backed tools** (`clientTools`): `read` (text and keyword outline), `edit` and `write` through
  `fs/*_text_file`, and `bash` through `terminal/*`, when the client offers them. They take the place of the
  built-in tools of the same names through `openSession(..., served)`, so `:session` does not depend on `:acp`.
- **The update fold** (`UpdateFold`): an external ACP agent's `session/update`s as cox events, pure and
  sanitized; ported now because it is the part of the archive's client that needs nothing unported.
- **`cox acp`**: each `session/new` loads the config of the folder the client names with the line's flags,
  joins the client's extra directories to the default root, and opens the session with surface `acp`. Guard
  warnings reach the client as notices, since stdout carries the protocol.
- **Tests**: the two conformance tests of `tests/conformance.rs`, the three of `server.rs`, the one of `map.rs`
  and the five of `client_events.rs` with its insta snapshot, compared as vendored (`fixtures/acp`,
  `fixtures/acp-snapshots`, through `scripts/archive_fixtures.py`). `cox acp` has its own end-to-end tests over an
  in-process pair with the scripted double.

### Differences from the archive

- The conformance client is the same JSON-RPC peer the server uses, speaking the wire shapes, instead of the
  reference Rust SDK client: no Kotlin SDK client runs on the native targets.
- The factory returns the session with what closes it (`Hosted`), so the store and the session lock are released
  when the client goes away; the archive returned the bare session.
- The client's `cwd` is made canonical before the session opens, as `cox run` does with its own; the archive used
  it as given. A folder that does not exist is therefore an error answer to `session/new`.

### Left

- The archive's ACP client (`client.rs`, `terminal.rs`) and `crates/cox-session/src/acp_session.rs`, the driver
  of an external agent: they need the permission engine's host side, path confinement and process terminals for
  the agent's `fs/*` and `terminal/*` calls, external-agent spawning and the plugin agents, none of which is
  ported. Their 8 + 2 + 2 unit tests come with them. The driver belongs in `:acp`, since `:acp` may depend on
  `:session` and not the other way round.
- MCP servers named in `session/new` (`mcpServers`) are ignored until `:mcp` is assembled into sessions.
- Keys come from the environment only, as in `cox run`.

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
