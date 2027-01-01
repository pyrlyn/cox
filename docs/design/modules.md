---
title: "Modules"
tags:
  - cox
  - module
---

# Modules

cox is one Gradle build of Kotlin Multiplatform modules under `modules/`; a directory there with a
`build.gradle.kts` is the module `:<name>`. This page gives each module its one-line reason and says what it may
depend on. It maps the archive's 37 crates as [plan.md](../plan.md#32-rust-crates-to-kmp-modules) describes.

## The rule

- A module's main code may depend only on the modules its row allows. Test code is not restricted.
- `:protocol` depends only on `:plugin-api`, the pure plugin contract, whose decision-point types cross the core's
  boundary as the archive's `cox-protocol` re-exported them. `:core` reaches the outside world only through interfaces declared in
  `:protocol`; if `:core` is about to open a socket, a file or a process, the code is in the wrong module.
- `:cli` wires everything together, so nothing may depend on it.
- The allowed graph has no cycles.

`./gradlew checkModuleGraph` (part of `check`) reads the table below and fails on any other edge, on a module
without a row and on a cycle. **The table is the only copy of the rules**: to add an edge, change the row in the
same pull request that needs it and say why in the description.

A row is a plan, not a promise that the module exists. Modules are created by the milestone that fills them;
names are working names and may change in that milestone's design doc.

## Table

| Module | May depend on | Why it exists | Milestone |
|---|---|---|---|
| `:protocol` | `:plugin-api` | `Submission`, `Event`, `Content`, errors, and the `Provider`, `Tool`, `Hook` and `Store` interfaces: every type that crosses a module boundary | K1 |
| `:tokens` | `:protocol` | The byte-count estimate of a request. Below `:core` and the providers because both size a request and neither may depend on the other | K1 |
| `:core` | `:protocol`, `:tokens`, `:models`, `:glob`, `:sanitize` | The agent loop as a pure state machine: turns, context assembly, permission engine, routing, compaction, token estimates. No I/O | K1 |
| `:models` | `:protocol` | The model catalog: context windows, prices, capabilities. Pure data | K2 |
| `:config` | `:protocol` | The one config owner: layering default < user < project < env < flags, with provenance | K5 |
| `:sanitize` | - | Terminal-safe text; a trust guard every surface needs without the rest of the TUI | K3 |
| `:i18n` | - | Message catalogs (en, ru, uk) and locale negotiation | K11 |
| `:render` | `:protocol`, `:sanitize`, `:syntax`, `:patch` | UI-neutral rendering model for markdown and diffs. `:syntax` because highlighting runs on its grammars and capture names, which `:render` colours (so its JVM tests colour scripted captures); `:patch` for the one line diff whose hunks a tool's diff, Review's diff and a hunk revert all cut | K6 |
| `:patch` | `:protocol` | The V4A patch engine: parse and stage, no filesystem; and the line diff, its unified hunks and the unified diff every surface prints | K3 |
| `:glob` | - | The glob pattern matcher and the UTF-8 order of strings. Below `:core`, `:search` and `:sandbox` because permission rules and the file search must read a pattern the same way and neither may depend on the other, and a listing, a walk and a picker sort in the one order | K3 |
| `:search` | `:glob` | The grep and glob engine: ignore-aware walk, match and rank | K3 |
| `:syntax` | - | tree-sitter outlines, the bash parser behind the risk classifier and the highlight queries (cinterop) | K3 |
| `:sandbox` | `:protocol`, `:glob` | Seatbelt, bubblewrap, Landlock and seccomp, path confinement and process trees: the platform trust guards | K3 |
| `:sandbox-testkit` | `:protocol`, `:sandbox`, `:glob` | An in-memory file tree with symbolic links, the confined file access over it and a scripted command runner: what the tests of every tool run against | K3 |
| `:tools` | `:protocol`, `:sandbox`, `:patch`, `:search`, `:syntax`, `:sanitize` | The built-in tools and their `Tool` implementations | K3 |
| `:provider` | `:protocol`, `:tokens`, `:models` | Shared HTTP and SSE client, credentials, retry and error mapping for every wire | K2 |
| `:provider-anthropic` | `:protocol`, `:models`, `:provider` | The Anthropic Messages wire | K2 |
| `:provider-openai` | `:protocol`, `:models`, `:provider` | The OpenAI Responses and Chat Completions wires | K2 |
| `:provider-gemini` | `:protocol`, `:models`, `:provider` | The Gemini wire | K2 |
| `:provider-sidecar` | `:protocol`, `:provider`, `:jsonrpc` | The native end of the provider sidecar: a `Provider` whose calls a JVM process built on Koog makes, the child it runs as and the wire both ends share. `:provider` for the retry loop the native wires use, `:jsonrpc` for the peer and the child pipe | Koog |
| `:provider-sidecar-jvm` | `:protocol`, `:models`, `:provider`, `:provider-anthropic`, `:provider-openai`, `:provider-sidecar`, `:jsonrpc` | The provider sidecar itself: a JVM program that makes the calls with Koog and answers over its stdio. The native wire modules for the rules both engines must share (cache marks, header values, the text of system blocks and tool results); the only module built for the JVM alone | Koog |
| `:provider-testkit` | `:protocol`, `:tokens`, `:provider` | Scripted and replay providers: scenarios and cassettes for offline tests | K1 |
| `:store` | `:protocol` | One SQLite file: schema and migrations, usage ledger, tool-output archive, FTS5, checkpoints, cloud runs | K4 |
| `:store-testkit` | `:protocol`, `:store` | A store in a scratch folder on a ticking clock: what the tests of the store and of every command that reads it run against | K4 |
| `:memory` | `:protocol`, `:store`, `:sandbox` | Cross-session memory: the fact files, the index the prompt carries, the memory tools (a fact links the workspace files it names, confined like any tool path) and extraction's dedup; vector memory behind a measured gate | K4 |
| `:jsonrpc` | - | JSON-RPC 2.0 peer and the newline framing over stdio that MCP and ACP share, so neither protocol depends on the other | K5 |
| `:mcp` | `:protocol`, `:provider`, `:jsonrpc` | MCP client and server over stdio and HTTP, OAuth, elicitation. `:provider` for its HTTP seam and SSE framing, so cox has one HTTP stack | K5 |
| `:ext` | `:protocol`, `:glob`, `:sanitize` | Instruction files, skills, commands, agents, hooks and the Claude Code settings import. `:glob` so a path rule reads its globs as permission rules do, `:sanitize` because a path rule's body is repository text the model sees | K7 |
| `:plugin-api` | - | The plugin contract (manifest, ABI `api = 1` payloads, widget tree); pure so guest SDKs can build on it. The manifest is decoded from a tree on every target; reading the TOML text is native only | K7 |
| `:plugin-host` | `:protocol`, `:plugin-api`, `:sanitize`, `:provider`, `:glob` | The WebAssembly plugin host on kwa; the only module that depends on kwa. `:provider` for the HTTP seam `cox_http` sends through, so cox has one HTTP stack | K7 |
| `:target` | - | Run targets over ssh, Docker, Lima and Colima: the argv rules are a trust guard with one owner | K5 |
| `:cloud-agents` | `:protocol`, `:provider` | Cursor Cloud Agents as a background-task backend | K7 |
| `:telemetry` | `:protocol`, `:provider` | The optional OTLP/HTTP exporter, off by default, and structured logging. `:protocol` for the events it folds into spans and the `EventTap` a session offers them to, `:provider` for its HTTP seam, so cox has one HTTP stack | K11 |
| `:voice` | - | Local push-to-talk transcription (whisper.cpp through cinterop) | K10 |
| `:session` | `:protocol`, `:core`, `:config`, `:models`, `:tokens`, `:provider`, `:provider-sidecar`, `:provider-anthropic`, `:provider-openai`, `:provider-gemini`, `:tools`, `:sandbox`, `:syntax`, `:store`, `:memory`, `:mcp`, `:ext`, `:plugin-api`, `:plugin-host`, `:target`, `:cloud-agents`, `:jsonrpc`, `:sanitize`, `:telemetry` | Session assembly as a library: provider, tools, MCP, skills, hooks, plugins, external agents, lineage, and the presence records every session keeps (archive `cox-ext`'s, here because the session assembly is where each session is wired, and `:ext` comes with K7). It picks the parser `read` and the shell classifier run on, so it names `:syntax`; `:jsonrpc` because an external agent is a child on pipes whose lines it reads, `:sanitize` for the agent's stderr in an error, `:telemetry` because every session is offered to the export where it is wired | K5 |
| `:app` | `:protocol`, `:core`, `:session`, `:config`, `:store`, `:ext`, `:search`, `:render`, `:tools` | The UI-agnostic app core every surface shares: `Timeline` fold, `Controller`, `Workspace`, `Inbox`, `Completer` | K5 |
| `:tui` | `:protocol`, `:app`, `:session`, `:render`, `:sanitize`, `:i18n`, `:search` | The terminal UI on tessera; the only module that depends on tessera | K6 |
| `:acp` | `:protocol`, `:app`, `:core`, `:session`, `:sanitize`, `:tools`, `:patch`, `:jsonrpc` | Agent Client Protocol server for Zed and JetBrains, and the fold of an external ACP agent's updates. `:core` for the session it drives, `:sanitize` because every agent-written string passes it, `:patch` for the unified diff an agent's whole-file edit becomes, `:tools` for splitting the editor's text into lines as every tool does | K5 |
| `:serve` | `:protocol`, `:app`, `:session`, `:store` | The app server and its restart policy | K5 |
| `:bridge` | `:protocol`, `:app` | Kotlin/Native framework (macOS) and C ABI (Windows, Linux) for the desktop clients | K10 |
| `:weft` | - | Weft UI model and agent control API. Deferred with K9 | K9 |
| `:cli` | any module | The `cox` executable: command surface and dispatch, and the line-based `--plain` surface | K0 |

## What exists today

- `:cli` (K0): `cox --version` and `cox --help`; `cox stats` since K4; the clap tree on `pyrlyn-kit:cli` and
  `cox config` since K5; `cox run -p` with text, json, stream-json and `--json-schema` since K5b, held to the
  archive's trycmd cases; `cox mcp`, `--on`, `cox doctor`, `cox completions`, `cox acp` and `cox app-server --stdio`
  since K5; the `--plain` screen-reader surface on every target since K6l
  ([[k6-tui#Plain surface and pointer (K6l)|k6-tui.md]]).
- `:provider-sidecar` and `:provider-sidecar-jvm` (2026-12-04): the provider sidecar on Koog, its native client
  and the JVM program with its runnable jar; `cox run`, `cox acp` and the terminal UI route provider calls
  through it when the JVM and the jar are found, the native wires otherwise. See [[koog-sidecar|koog-sidecar.md]].
- `:protocol`, `:tokens`, `:core` and `:provider-testkit` (K1): the wire contract, the session loop and the scripted
  provider. See [[k1-core-loop|k1-core-loop.md]].
- `:provider`, `:provider-anthropic`, `:provider-openai` and `:models` (K2): the shared provider layer, the three
  wires and the model catalog. See [[k2-providers|k2-providers.md]]. `:provider-gemini` is not created: the
  archive served Gemini through the Chat wire of `:provider-openai`, and K2 ports that; a native wire is an open
  question.
- `:glob`, `:sanitize`, `:patch`, `:search`, `:syntax`, `:sandbox`, `:sandbox-testkit` and `:tools` (K3): the glob
  matcher, terminal-safe text, the V4A engine, the search engine, tree-sitter outlines and the bash parse tree, path
  confinement with the sandbox and the command runner, and the core tools. The permission engine is in `:core`.
  See [[k3-tools|k3-tools.md]]. Since K6r `:patch` also holds the line diff and its unified hunks, and `:syntax` the
  highlight queries of every grammar (and the Dockerfile grammar) behind `TreeSitterHighlights`. Since K6p `:glob`
  holds `Utf8Order`, the one UTF-8 string order the sandbox's listings, the search and the pickers sort by, and
  `:search` the picker's rank and the `@` picker's workspace walk.
- `:store` and `:store-testkit` (K4): the SQLite store (sessions and rollouts, the usage ledger, the tool-output
  archive, full-text search, checkpoint rows, memory entries, session locks, the change feed) and the scratch store
  the tests run against. See [[k4-storage|k4-storage.md]].
- `:config` (K5): the layered config checked against the archive's schema, the project guard list, provenance
  and the comment-keeping edits. See [[k5-surfaces|k5-surfaces.md]].
- `:session` (K5b): the session assembly every surface opens through: provider, built-in tools over the host's
  files, shell and sandbox, the D7 approval downgrade, store, lock, checkpoints and memory; since K5w the MCP
  servers in effect, run targets from the config, the tools `cox mcp` serves and the shared doctor rows. See
  [[k5-surfaces#:session and cox run -p (K5b)|k5-surfaces.md]]. Since K6s every session it opens keeps a presence
  record under the cox home, and lists the other sessions of its project
  ([[k6-tui#Presence (K6s)|k6-tui.md]]). Since K7c it reads the instruction files, skills, slash commands and agent
  definitions through `:ext` when it opens, and adds the `skill` tool
  ([[k7-extensions#Claude Code compatibility (K7c)|k7-extensions.md]]). Since K7e it checks and wraps each granted
  plugin's external agents and installs their drivers on the session for K8's dispatch
  ([[k7-extensions#External agents from plugins (K7e)|k7-extensions.md]]), and the cloud agent drivers of its
  `[[cloud_agents]]` entries beside them.
- `:cloud-agents` (K7e): the Cursor Cloud Agents wire and client over `:provider`'s transport, with the run stream's
  resume; the `cloud_runs` table in `:store`. See
  [[k7-extensions#Cursor Cloud Agents (K7e, second part)|k7-extensions.md]].
- `:telemetry` (K11): the OTLP/HTTP export of a session's spans, off unless the user names a collector. See
  [[k11-telemetry|k11-telemetry.md]].
- `:ext` (K7c): instruction files and their `@` includes, front matter, skills and the `skill` tool, slash
  commands from files, agent definitions with the shipped presets, path rules and output styles; the hook runner and
  Claude Code's `settings.json` import, which `:cli` adds to every config load. See
  [[k7-extensions#Claude Code compatibility (K7c)|k7-extensions.md]].
- `:mcp` (K5): the MCP client over stdio and Streamable HTTP, discovery, tool trust, OAuth, elicitation, and the
  server that offers cox's tools over stdio, and the platform keyring. Sessions and `cox mcp` use it since K5w. See
  [[k5-mcp|k5-mcp.md]].
- `:jsonrpc` and `:acp` (K5): the JSON-RPC peer and stdio framing, the ACP server with client-backed tools and the
  fold of an external agent's updates; `cox acp` in `:cli`. See [[k5-surfaces#:acp and cox acp|k5-surfaces.md]].
  Since K7e `:acp` is also the per-turn ACP client of a plugin's `acp` external agents.
- `:app` (K5): the app-server wire, the serving loop with its session bookkeeping, and the workspace; `cox
  app-server --stdio` in `:cli`. The timeline fold and the controller come with the desktop clients (K10): the
  terminal UI folds the session's events itself, as the archive's did ([[k6-tui|k6-tui.md]]). See
  [[k5-surfaces#The app server: :app, cox app-server --stdio and :serve|k5-surfaces.md]].
- `:serve` (K5): the `cox serve` supervisor, its restart policy and its owner-only socket; no command runs it yet.
- `:render` (K6r): the UI-neutral rendering model: themes and theme files, colour depth, glyphs, the styled
  document, markdown, highlighting colours, the diff model and its lines, word wrap and link marks. `:tui` draws it
  on tessera since K6c; since K6o it also saves the theme editor's file and names the theme files it skipped. See
  [[k6-tui#:render (K6r)|k6-tui.md]].
- `:tui` (K6t, K6c, K6v, K6m, K6o, K6p, K6s, K6e, K6l): terminal capabilities and escapes, the keymap and its files,
  slash commands, the composer and vim keys, the state with its fold of the session's events, the cells, the status line
  and `[tui]` settings (common code); the loop on tessera's inline screen, the view on tessera's widgets and the
  snapshot writers (POSIX). `cox` without `run` opens it on a session, and on Windows says it is not built yet; `cox
  sessions` shares its tree prefix, so `:cli` depends on it from common code. The `Ctrl+G` diff view and the rewind
  timeline since K6v, the approval and question modals since K6m, the agents, rollout and context overlays, the theme
  editor and the user's theme files since K6o, the pickers ranked through `:search` since K6p, the sibling sessions in
  `/agents` from the presence records since K6s, the pointer shape under the mouse and a click that folds a card since
  K6l. K6e adds OSC 8 links, the OSC 11 background query, the `tui.status_line` command (run by `:cli`), the `cox
  doctor` rows for the terminal and keybindings, and `/fork` and `/handoff` into child sessions through `:session`'s
  `SessionSpec.origin`. See [[k6-tui#State, cells and frame (K6c)|k6-tui.md]], [[k6-tui#Pickers (K6p)|k6-tui.md]] and
  [[k6-tui#Terminal extras (K6e)|k6-tui.md]].
- `:plugin-host` (K7b, K7k): the plugin host on kwa. `PluginLoader` loads a `:plugin-api` manifest and its module;
  `PluginHost` is one worker per plugin with a control and an event lane. Underneath are extism's kernel ABI
  (`extism:host/env`), its call sequence, deadlines as kwa gas, the memory cap as kwa's store cap, WASI preview 1
  only when the manifest asks, and `HostFunctions`, the seam K7h fills (every `cox:host/v1` import is a stub that
  answers an error until then). kwa reaches only the macOS and Linux source sets; on Windows and the JVM the loader
  says plugins are not available on this platform yet. `mise run bench:plugins` times the real host path. K7g adds
  discovery, the package digest, grants keyed by digest (`EffectiveGrants`), WASI mounts from granted `fs` roots, the
  install layout with one previous version, and `stop`; `:cli`'s `cox plugin` and doctor rows sit on it. K7d adds
  the session's ends: `LivePlugins` (load under the grant, `cox_init` once, contributions the surface cannot show
  dropped with a notice), `PluginHooks` (a plugin's `cox_hook` as one more source of the hook chain), `WasmTool`
  (`wasm__<id>__<tool>`), `StoreKv` (the store's kv behind `PluginKv`) and `providerHostInNet`. `:session` loads the
  granted plugins on macOS and Linux (`PluginParts` in `HomeParts`). K7u adds installing from a git repository or an
  https archive (`InstallSource`, `fetchSource`, `Staging`), through two seams, `CommandRunner` for `git` and `tar`
  and `ArchiveDownloader` for the bytes. See
  [[k7-extensions#The host on kwa (K7k)|k7-extensions.md]],
  [[k7-extensions#The plugin lifecycle (K7g)|k7-extensions.md]],
  [[k7-extensions#The adapters (K7d)|k7-extensions.md]] and
  [[k7-extensions#Plugin distribution (K7u)|k7-extensions.md]].

Every other row is filled by its milestone.

## Conventions every module gets

The `cox.module` convention plugin (in `build-logic/`) gives each module:

- the targets `macosArm64`, `linuxX64` and `mingwX64`, and a `jvm` target that only runs tests;
- explicit API mode, so what a module exposes to others is always written out;
- warnings as errors;
- `kotlin.test` for `commonTest` (JUnit runs it on the JVM);
- a `check` that compiles main and test code for every target and links every debug executable, so a break on
  another OS shows up on the host you build on.

Platform code goes in `macosMain`, `linuxMain` and `mingwMain`, and in `posixMain` for what macOS and Linux share
(descriptors, `openat`, `realpath`); Windows stays apart in `mingwMain`.
