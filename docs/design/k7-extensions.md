# K7 Extensions and plugins

K7 rebuilds two parts of the archive. The first is its extension points: instruction files, skills, slash commands,
agent definitions, hooks and Claude Code settings (`crates/cox-ext`). The second is its WASM plugins: the
manifest and ABI `api = 1` (`crates/cox-plugin-api`) and the host (`crates/cox-plugin`), with external and cloud
agents, distribution, Jev and the Kerf IDE contract built on them. The exit check in [plan.md](../plan.md) is
"archive example plugins and a Claude Code setup work unchanged". This page records how the port is built and where
it differs from the archive. It grows with each pull request of the milestone.

## Slices

| Slice | What | Pull request |
|---|---|---|
| K7a | This design, the kwa readiness check, the decisions below | this pull request |
| K7b | The readiness benchmark: kwa pinned as an included build, the plugin fixtures from a saved script, decode, validate, instantiate and call times against the budgets | |
| K7c | Claude Code compatibility (`:ext`): `AGENTS.md` and `CLAUDE.md` instruction files, front matter, skills, slash commands, agent definitions, hooks, Claude Code's `settings.json`; no WASM | [#158](https://github.com/pyrlyn/cox/pull/158) (instruction files, front matter, skills, commands, agents); this pull request (hooks and Claude Code's settings) |
| K7i | `:plugin-api`: the `plugin.toml` manifest, the ABI `api = 1` payloads, the UI widget tree and capability names, with drift tests against the archive's schemas | [#157](https://github.com/pyrlyn/cox/pull/157) |
| K7k | `:plugin-host` on kwa: the extism kernel ABI (`extism:host/env`), the call sequence, one worker per plugin, deadlines through gas | |
| K7h | The cox host functions (`cox:host/v1`) | |
| K7g | Discovery, package digest, grants, WASI mounts, update, rollback and remove | |
| K7d | The adapters: hooks, tools, provider, event tap, advisor, UI render | |
| K7e | External agents from plugins (archive P35) and Cursor Cloud Agents as a background-task backend (P56) | |
| K7u | Distribution: install from git or a URL under the same digest and grant checks (P53) | |
| K7j | Jev, the first real plugin again (P21) | |
| K7f | The Kerf IDE contract: manifest tables and permission classes (P70, archive T380) | |
| K7x | All of the above in one tree and the exit check | |

K7c needs no WASM and runs in parallel with K7b. K7i is pure Kotlin and can start alongside K7b too. The host
slices (K7k, K7h, K7g, K7d) follow K7b's numbers.

## kwa readiness (K7a)

The plan has K7 begin with a check of what [pyrlyn/kwa](https://github.com/pyrlyn/kwa) can do. This check was
made against kwa `main` at `0e1977c9` (2026-12-02) and the archive at `1e4aa23`.

### What the archive's plugins need

| Plugin | Guest | WASI | Needs from the engine |
|---|---|---|---|
| `plugins/examples/rust`, `examples/surfaces`, `jev`, `cursor` | Rust, `wasm32-unknown-unknown`, `cox-plugin-sdk` over `extism-pdk` | off | WebAssembly 2.0 without SIMD |
| `plugins/examples/go` | TinyGo, `wasip1` | on (clocks, random, `fd_write`) | WebAssembly 2.0, WASI preview 1 |
| `plugins/examples/kotlin` | Kotlin/Wasm `wasmWasi`, the archive's own Kotlin PDK | on | exception handling, WasmGC, typed function references |
| `plugins/examples/dart` | none: MCP only | — | — |

Every WASM guest imports two modules. The first is `extism:host/env`, extism's kernel: memory blocks,
`load_*` and `store_*`, input and output, `error_set`, `var`, `config`, `log`. The second is cox's own
`cox:host/v1`. The host also follows extism's call sequence: it probes for optional exports, then calls
`reset`, sets the input, calls the export, and reads back the output or the error. The archive also cancelled
any call at a per-call deadline from a watchdog thread.

### What kwa has

kwa decodes, validates and executes WebAssembly 2.0 without SIMD, and passes the official core tests outside
`simd/`. Several instances link in one store. Kotlin can define host functions and read and write a guest's
memory. Each store has a memory cap and optional instruction gas. All 46 WASI preview 1 calls are in, and the
official WASI testsuite passes. The engine is therefore ready for the Rust and Go plugins. What runs them is
missing, and it belongs in cox: the extism kernel ABI and the cox host functions, on kwa's host-function API.

### What is missing in kwa

Filed on 2026-12-05, as Ivan approved:

| Gap | Needed by | kwa issue |
|---|---|---|
| Exception handling (`try_table`, `throw`, `throw_ref`, `exnref`) | Kotlin plugins | [#13](https://github.com/pyrlyn/kwa/issues/13) |
| WasmGC and typed function references | Kotlin plugins | [#14](https://github.com/pyrlyn/kwa/issues/14) |
| Interrupting a running call from another thread | every plugin's deadline | [#15](https://github.com/pyrlyn/kwa/issues/15) |
| A `mingwX64` target and the Windows WASI host | plugins on Windows | [#16](https://github.com/pyrlyn/kwa/issues/16) |
| WebAssembly text input, or a decision not to support it | the cursor-cloud fixture, which is WAT text | [#17](https://github.com/pyrlyn/kwa/issues/17) |

Three gaps depend on what K7b measures, and are filed only if the numbers call for them:

- reusing compiled code across stores;
- published start-up numbers for a realistic module;
- a host-function form that allocates less.

kwa has no tag, release or Maven artifact, so cox pins a commit through an included build, as it does tessera.
SIMD, threads and the Component Model are not needed by any archive plugin.

### The budget

The archive's budget is at most 50 ms warm start per plugin. Per-call budgets are a 5 ms p95 for render and
hook calls, with a 20 ms render deadline. The archive measured 57–97 ms cold on Wasmtime and never measured a
warm start. kwa publishes only the whole-process start-up of tiny modules, 4–5 ms. Its interpreter runs well
behind compiled Wasmtime code, so the per-call budgets are the risk. Nothing is frozen before K7b measures it.

## Decisions

Ivan decided on 2026-12-05:

- **Plugin fixtures come from a saved script, and the binaries are committed.** A Python script under
  `scripts/` builds the archive's Rust and Go plugins from its sources with Rust and TinyGo pinned in mise. It
  writes the `.wasm` files and their checksums into `fixtures/`, and CI uses them without building. This
  follows the rule that vendored files come only from saved, tested scripts.
- **kwa gaps are kwa issues, and the Kotlin plugin waits for them.** The exit check covers the Rust and Go
  plugins and a Claude Code setup. `plugins/examples/kotlin` runs once kwa closes #13 and #14, and the Kotlin
  PDK audit ([#101](https://github.com/pyrlyn/cox/issues/101)) goes with it. Until #15 lands, deadlines are
  approximated with gas.
- **No plugins on Windows until kwa builds there.** The plugin host lives in `posixMain`. On Windows,
  `cox doctor` and plugin loading say plugins are not available yet. Instruction files, skills, commands,
  agents and hooks need no WASM and work on every target.

## Claude Code compatibility (K7c)

### Ported

- `:ext`, from `crates/cox-ext`: front matter (`FrontMatter`, `Header`), the instruction chain (`Instructions`:
  the cox home's `AGENTS.md`, Claude's home `CLAUDE.md`, then every folder from the git root down to the working
  directory, `@path` includes three levels deep with the cycle notice, the token budget with its drop notice),
  skills (`Skills`, `SkillTool`), slash commands from files (`Commands`, with `$ARGUMENTS`, `$1`, `` !`cmd` `` and
  `@file` expansion behind an `Includes` the caller supplies), agent definitions with the shipped `explore` and
  `shell` presets (`Agents`), path rules (`Rules`) and output styles (`Styles`). Presence is in `:session` since
  K6s and memory in `:memory` since K4, so neither is here.
- The archive's tests, with its fixtures copied by `scripts/archive_fixtures.py` into `fixtures/ext`,
  `fixtures/ext-snapshots` and `data/agents` (the presets ship embedded). Common tests run on the JVM and natively;
  the tests that read the block-YAML fixtures and presets are native, where the YAML reader is.
- The wiring. `:session` reads the extensions once when a session opens (`Extensions`, on `Opened`): the
  instruction files and the skills index join the instructions block of the system prompt after its first line,
  through `SessionSetup.stable`, in the archive's order and under `context.instruction_budget_tokens`; the deferred
  `skill` tool joins the tools, so `tool_search` finds it; a broken file is a warning on `Opened.warnings` and is
  skipped. The terminal UI lists the file commands in the `/` palette and `/help` after the built-ins and sends
  them to the session as commands, as the archive's did.

- Hooks (second K7c pull request): `ShellHooks` runs the `[[hooks.<Event>]]` entries over Claude Code's protocol (payload
  on stdin, verdict on stdout, exit 2 blocks) through a `HookProcess` the session supplies. It uses Claude's matcher
  (exact name, or a regex when the text has regex characters), the one chaining rule `Hooks.chain`, and `HookChain`,
  which puts the user's hooks before plugin hooks in plugin-id order. `[hooks]` is typed in `:protocol`
  (`HooksConfig`, `HookConfig`, `HookKind`), and `:config` fills the event arrays the way it fills providers.
- Claude Code's `settings.json` (`ClaudeSettings`): the permission rules and the hooks of `~/.claude/settings.json`
  (the user layer) and of the repository's `.claude/settings.json` and `.claude/settings.local.json` (the project
  layer, so the guard list reads them as a repository's) join every config load in `:cli` while
  `permissions.import_claude_settings` is on. A file that does not parse is a warning on stderr.

### Differences from the archive

- Front matter is read by the kit's `yaml-aot` (YAML 1.2 core schema) instead of serde-saphyr. `yes`, `no`, `on`
  and `off` stay text, a quoted `'true'` is a boolean as in the archive after its move to serde-saphyr. The reader
  is native only, so `:ext` takes it as a `HeaderReader`: the host machine supplies the kit's, and the JVM tests
  read flow YAML through a JSON reader.
- A machine without a header reader reads no extension or instruction files at all. Test machines have none, so a
  session test never reads the real `~/.claude` or `~/.cox`.
- A command file whose name has a space is skipped with a notice: the palette and the parser split on
  whitespace, so no line could call it.
- The `skill` tool joins only when there is a skill to hand out; the archive always added it.
- A path rule's globs are read by `:glob`, where `*` crosses `/`; the archive's rules matched with
  `literal_separator`. Nothing reads rules yet (below).
- There is no `minimal` profile yet, so the skills index always joins the instructions block.
- An `http` hook is a failure the caller fails open on: there is no web client with the private-address guard yet.
- Claude's `env` block is not read; the archive read it and left it out of the layer, since no config key takes it.
- `keybindings.json` is read by `:tui` since K6 (`KeymapLoader.claudeKeybindings`), so it is not in `ClaudeSettings`.

### Left for later slices

- Firing hooks. The core has no hook seam yet. The fire points (`UserPromptSubmit`, `PreToolUse` before the
  permission engine, `PostToolUse` and its failure, `Stop`, `SessionStart`, `SessionEnd`, compaction and subagents)
  and a `HookProcess` that runs the line through the session's sandbox on pipes, as the status line command runs,
  come together with a `SessionSetup.hook`. Until then hooks are read and checked but not run.
- `harness.rs` (the memory index rebuild for an outside harness): it serves memory, which is `:memory`'s, and has no
  caller until a harness surface exists.
- Running a file command. The archive never expanded one at runtime either; `Commands.expand` is ported and
  tested, and running it needs the `` !`cmd` `` includes to go through the session's sandbox. Until then the core
  answers a file command, as it answers `/skills`, with "not supported yet".
- Agent definitions are read and on `Opened.extensions`; the subagent tool that uses them is K8.
- Path rules need the core to report the files a request touches, and output styles need `/output-style`; both
  are ported with tests and not wired.
- Plugin skills and agents (`Skills.merge`, `Agents.merge`) join once the plugin host loads plugins (K7g).

## Modules

| Module | Archive | Targets |
|---|---|---|
| `:ext` | `cox-ext`, without presence (K6s) and memory (K4) | every target and `jvm` |
| `:plugin-api` | `cox-plugin-api` | every target and `jvm` |
| `:plugin-host` | `cox-plugin` | macOS and Linux, where kwa builds |
| `:cloud-agents` | `cox-cursor-cloud` | every target |

## The plugin contract (K7i)

`:plugin-api` ports `cox-plugin-api` (`abi.rs`, `manifest.rs`, `ui.rs`, `lib.rs`) at `1e4aa23`. It depends on no other
module and does no I/O, so a guest SDK can build on it. It holds the `plugin.toml` manifest and its validation, the
ABI `api = 1` payloads and the widget tree.

### Ported

- The manifest: `PluginManifest` and every table the archive has: `limits`, `capabilities` (events, hooks, tools,
  `invoke`, `context`, `kv`, `model`, `net`, `fs`, `decide`, `ui`, `terminal`, `desktop` and the Kerf `ide` classes),
  `[[provider]]`, `[[models]]`, `[[mcp]]`, `[[language_servers]]`, `[[debug_adapters]]`, `[[external_agents]]`,
  `[[cloud_agents]]`, `[[agents]]` and `[[skills]]`. `parseManifest` takes a JSON tree and refuses an unknown key at
  every level; `parseManifestToml` reads the text with `pyrlyn.kit:toml` (native targets).
- `PluginManifest.validate()` with the archive's checks in its order, and each `ManifestError` with the archive's
  message: the id rule, tool, server and agent names once prefixed, `net` host patterns, `fs` roots, render targets,
  the `[[mcp]]` transport, `key_env` and env names, the data-only rule for a package without `wasm`, duplicate and
  unrouted servers, agent files and skill folders, `surfaces` and the surface tables. `Capabilities.netAllows`,
  `terminalKeys`, `IdeCaps.grantLines`, `isPluginId` and `isPackagePath` are public, as they were.
- The ABI payloads: init, events and effects, hooks, tools, commands (a closed `CommandOut` with no submission
  variant), render, provider and model calls, `cox_http`, the decision points with batched questions, `AbiError`,
  and the desktop parts (inspector, toolbar, palette, notices and the canvas with its caps and checks). `AbiJson` is the
  Json they are read and written with.
- The widget tree and its caps (512 nodes, depth 8, 16 KiB of text) and the link rule.
- The archive's tests for the crate, ported: the manifest tests (twice: over trees on every target, and over the
  archive's own TOML text on native), the ABI, canvas and widget tests.
- The two schemas, `docs/plugin.schema.json` and `docs/plugin-abi.schema.json`, vendored by
  `scripts/archive_fixtures.py` into `data/plugin-schema/` like the other archive files. `SchemaDriftTest` holds the
  Kotlin serializers' descriptors to them: the set of types, every field and its wire name, whether it is required,
  whether it may be null, the type and number width (`u16`, `u32`, `u64`), enum values, the variants of each tagged
  union and the defaults. It was checked to fail when a field is renamed or retyped.

### Differences from the archive

- The archive's drift tests generated the schemas from the Rust types and compared them with the files. There is no
  generator here, so the test reads the files and compares them with the serializers' descriptors instead. A change
  to a schema now fails a Kotlin test, and so does a change to a Kotlin type; it does not regenerate the file.
- The third archive test, `plugin_api_reference_covers_both_schemas` (the field index in `docs/plugins.md`), is not
  ported: cox has no copy of that page yet.
- Parse errors say `Encountered an unknown key 'x'` (kotlinx) where the archive's figment said `unknown field`. The
  tests check for the key's name.
- `validate()` returns the first `ManifestError` or `null` where Rust returned `Result`; a bad tree raises
  `ManifestParseException`.
- Names that clash with Kotlin: `Widget.SelectList` is the archive's `Widget::List` (wire tag `list`), and
  `CallTarget.Own` is `CallTarget::OwnProvider`. `CommandOut.Notice` carries `level` and `text` itself, which is how
  serde flattened the archive's newtype variant, and `toNotice()` gives the `PluginNotice`. `DecideOut.Reply` holds the
  archive's `DecideOut::Advice(Option<Advice>)`. `Surface.name()` and `CloudBackend.name()` are `wireName`.
- Unsigned fields keep their width (`UInt`, `UShort`, `ULong`) so a negative or oversize number is refused as it was.
  `selected: Option<usize>` is `ULong?`.
- `serde_json::Value` is `JsonElement`. The archive's `Value` sorted object keys on output (serde_json without
  `preserve_order`); a `JsonElement` keeps the order it was built in. Headers and env maps are written in key order
  as the archive's `BTreeMap` was.
- `ProviderCall.base_url` is left out of the JSON when absent and every other optional field is written as `null`,
  which is what the archive's serializer did.
- Lengths that were `str::len` (HTML, text caps, links) count UTF-8 bytes, and those that were `chars().count()`
  (titles, selections, cuts to 80) count Unicode scalar values, not UTF-16 units. A `{:?}` of a string in an error is
  quoted with the escapes of a quote, a backslash, `\n`, `\r`, `\t`, NUL and control characters; Rust also escapes some
  other non-printable characters.
- The wire tag of `Answer::Noul` is still `noul`: the archive's tests pin it.

### Left for later slices

- `:protocol` does not re-export `:plugin-api` as the archive's `cox-protocol` did. That would make `:protocol` depend
  on it; the host slices (K7k and K7d), which are the ones that convert `JsonElement` fields into protocol values,
  decide where the re-export belongs.
- Reading `plugin.toml` from a file, checking that `id` matches its directory and confining paths under the package
  stay with the loader (K7g).
- Floats are written the Kotlin way (`1.0E-7`), not as `1e-7`. No payload the archive pins holds one.
