# cox rewrite plan: Kotlin Multiplatform and Kotlin/Native

This is the plan for rewriting cox from scratch in Kotlin Multiplatform (KMP), with Kotlin/Native as the
shipping runtime. The source of truth for behaviour is the archived Rust implementation,
[pyrlyn-archive/cox](https://github.com/pyrlyn-archive/cox) at `1e4aa23` (its `plan.md`, `done.md`, `todo.md`,
`docs/` and tests). What the archive did and did not finish is in [archive-analysis.md](archive-analysis.md);
every task is a GitHub issue, listed in [tasks.md](tasks.md).

## 1. Goals and non-goals

Goals:

1. One agent core with the same contract as the archive: `Submission` values in, typed `Event` values out, every
   surface (TUI, headless, ACP, MCP, app server, desktop) consuming the same event stream (archive D2, D11).
2. Native binaries for macOS arm64, Linux x64 and Windows x64 from one Kotlin code base, with no JVM at run time.
3. Behaviour parity with archive `main` for everything marked done, proven by tests ported from the archive
   (fixtures, cassettes, snapshots), before new features land.
4. A native UI embedding layer built on Weft (section 6): one agent-readable UI description that cox renders
   natively on macOS, Windows and Linux, and that an agent can read, validate, patch and drive.

Non-goals for the rewrite:

- A line-by-line port of the Rust crates. The crate boundaries are a starting map (section 3), not a contract.
- Porting Rust-only build work: cargo/sccache/LTO tuning (archive P61), crate splits (P32), cargo-dist, Renovate
  rules for crates. Their goals (fast builds, small binaries) carry over; the means do not.
- Reusing the archive's Swift and C# desktop code as is. The desktop clients are rebuilt over the Kotlin core
  (section 7, milestone K10).

## 2. Decisions carried over from the archive

The archive's decisions D1-D16 (archive `plan.md` section 0) still hold unless this table changes them.

| # | Decision in the archive | In the rewrite |
|---|---|---|
| D1 | One Cargo workspace, one static binary, a macOS app linking `cox-ffi` | One Gradle KMP build, one native executable per target, a Kotlin/Native framework (macOS) and a C ABI library (Windows, Linux) for the desktop clients |
| D2 | Pure core state machine, side effects only through traits in `cox-protocol` | Kept. Interfaces in `:protocol`; the core runs on coroutines and never does I/O itself |
| D3 | Own thin provider layer, no LLM framework | Changed on 2026-12-04: the provider calls move to JetBrains Koog, run in a JVM sidecar beside the native `cox` ([koog-sidecar.md](design/koog-sidecar.md)). The `Provider` contract, routing, pricing and retries stay cox's own; the native wires stay as the fallback |
| D4 | Adopt existing formats verbatim (AGENTS.md, Agent Skills, Claude Code hooks and settings, MCP, ACP) | Kept |
| D5 | Route by job tier, never up | Kept |
| D6 | Token economy is core | Kept; the archive's measured mechanisms are the acceptance bar (K8) |
| D7 | Sandbox on by default (Seatbelt, bubblewrap or Landlock plus seccomp); Windows has no sandbox and a loud warning | Kept; native calls through cinterop |
| D8 | Diff-shaped edits (`str_replace` with fallback, V4A `apply_patch`) | Kept, with the archive's patch tests ported first |
| D9 | One SQLite file plus human-readable rollouts | Kept; SQLite through the shared Kotlin/Native driver, FTS5 included |
| D10 | ratatui TUI in TEA form, inline viewport | Kept as a design (TEA, inline viewport, snapshot per state); the toolkit MUST be [pyrlyn/tessera](https://github.com/pyrlyn/tessera) |
| D11 | Four surfaces from day one | Kept, plus the app server and the desktop bridge |
| D12 | No test touches the network or needs an API key | Kept: scripted and replay providers, temp-dir tools |
| D13 | One config file, every flag is a key | Kept; the archive's `config/default.toml` and its JSON schema are the fixture |
| D14 | Everything not written by cox is untrusted | Kept; the archive's trust-boundary tests are ported in K3 |
| D15 | Design doc before each component | Kept: every milestone opens with a one-page design doc under `docs/design/` |
| D16 | `tracing` with an optional OpenTelemetry exporter | Structured logging with an optional OTLP/HTTP exporter (K11) |

## 3. Module structure

One Gradle build with the Kotlin Multiplatform plugin. Names are working names; each module gets a one-line
reason in `docs/design/modules.md` (K0), as the archive did in `docs/design/crates.md`.

### 3.1 Targets

| Target | Why |
|---|---|
| `macosArm64` | Primary development and shipping target (CLI, TUI, macOS desktop framework) |
| `linuxX64` | Servers, containers, CI, run targets (archive P68) |
| `mingwX64` | Windows CLI and the Windows desktop client (archive P57, P58) |
| `jvm` | Only where it pays: fast unit tests of `commonMain` code, IDE previews and tooling. Never shipped |

`linuxArm64` and `macosX64` are added only when a user needs them. Platform code lives in `appleMain`,
`linuxMain`, `mingwMain` and a shared `posixMain` (macOS plus Linux) source set.

### 3.2 Rust crates to KMP modules

| Archive crate(s) | KMP module | Notes |
|---|---|---|
| `cox-protocol` | `:protocol` | `Submission`, `Event`, `Content`, errors; `Provider`, `Tool`, `Hook`, `Store` interfaces |
| `cox-core`, `cox-permission`, `cox-tokens` | `:core` | Turn loop, context assembly, permission engine, routing, compaction, token estimates |
| `cox-config` | `:config` | Layering default < user < project < env < flags with provenance; shares rtok's config layering |
| `cox-session` | `:session` | Session assembly as a library: provider, tools, MCP, skills, hooks, plugins, lineage |
| `cox-app` | `:app` | UI-agnostic app core: `Timeline` fold, `Controller`, `Workspace`, `Inbox`, `Completer` |
| `cox-provider`, `cox-provider-http`, `-anthropic`, `-openai`, `-testkit` | `:provider`, `:provider-anthropic`, `:provider-openai`, `:provider-gemini`, `:provider-testkit` | Shared HTTP plus SSE client; scripted and replay providers in the testkit |
| `cox-models` | `:models` | Vendored model catalog (models.dev rows), prices, capabilities |
| `cox-tools`, `cox-patch`, `cox-search`, `cox-syntax`, `cox-web` | `:tools`, `:patch`, `:search`, `:syntax` | Core eight tools, V4A patch, ignore-aware grep and glob, tree-sitter outlines, web fetch |
| `cox-sandbox` | `:sandbox` | Seatbelt profiles, bubblewrap, Landlock and seccomp through cinterop, path confinement, process trees |
| `cox-store` | `:store` | SQLite schema and migrations, usage ledger, tool-output archive, FTS5, checkpoints |
| (memory in `cox-core`/`cox-store`; open PRs #488, #503) | `:memory` | Cross-session memory; vector memory behind a measured gate (K4) |
| `cox-mcp` | `:mcp` | MCP client and server, stdio and HTTP, OAuth, elicitation; shares rtok-kotlin's MCP code where it fits |
| `cox-acp` | `:acp` | Agent Client Protocol server for Zed and JetBrains |
| `cox-ext` | `:ext` | AGENTS.md and CLAUDE.md hierarchy, skills, commands, agents, hooks, `.claude/settings.json` import |
| `cox-plugin-api`, `cox-plugin`, `cox-plugin-fixtures` | `:plugin-api`, `:plugin-host` | WASM plugin host over [pyrlyn/kwa](https://github.com/pyrlyn/kwa), the Kotlin WebAssembly runtime built on Kotlin/Native; ABI `api = 1` compatible with archive plugins. Do not adopt another WASM engine. K7 began with a readiness check ([k7-extensions.md](design/k7-extensions.md#kwa-readiness-k7a)); missing pieces are issues in pyrlyn/kwa |
| `cox-render`, `cox-sanitize`, `cox-i18n` | `:render`, `:sanitize`, `:i18n` | Markdown and diff rendering model, terminal-safe text, translations (en, ru, uk) |
| `cox-tui` | `:tui` | cox's agent TUI (TEA state, inline viewport, themes, composer, approvals; snapshot tests per state), built on [pyrlyn/tessera](https://github.com/pyrlyn/tessera). Archive pieces map to `tessera-core` (cell buffer, `Canvas`, `Style`), `tessera-terminal` (events, POSIX backend, `FrameRenderer` diffs, capability detection), `tessera-ui` (`Ui` DSL, layout, focus, `Theme`, `runApp`, `UiTester`) and `tessera-widgets` (inputs, collections, overlays). The Terminal UI MUST use tessera; do not build a custom TUI stack |
| `cox-serve` | `:serve` | App server with restart policy (archive T66.16-T66.21) |
| `cox-target` | `:target` | Run targets over ssh, Docker, Lima, Colima |
| `cox-telemetry` | `:telemetry` | OTLP/HTTP exporter, off by default |
| `cox-voice` | `:voice` | Local push-to-talk transcription (whisper.cpp through cinterop), late |
| `cox-cursor-cloud` | `:cloud-agents` | Cursor Cloud Agents as a background-task backend |
| `cox-ffi` | `:bridge` | Kotlin/Native framework for macOS and `@CName` C ABI for Windows and Linux; replaces UniFFI |
| (new) | `:weft` | Weft UI model, validator, patch operations, agent read and control API (section 6). K9 is Deferred |
| `cox` (CLI) | `:cli` (executable `cox`) | Command surface: TUI, `run -p`, `acp`, `mcp`, `doctor`, `config`, `stats`, `sessions`, `expand` |
| `workspace-hack` | - | Not needed |
| `plugins/` (jev, sdk, sdk-go, sdk-kotlin, examples) | `plugins/` | Example plugins and SDKs; Jev ported as the first plugin again |
| `evals/` (Python, uv) | `evals/` | Kept in Python, driving the native binary |
| `desktop/macos` (Swift), `desktop/windows` (C#) | `desktop/` | Thin native shells over `:bridge` (K10). Weft renderers wait on deferred K9 |

### 3.3 Dependency direction

`:cli` depends on everything; surfaces (`:tui`, `:acp`, `:mcp` server side, `:serve`, `:bridge`) depend on
`:app`, `:session` and `:protocol`; `:core` depends only on `:protocol` and pure helpers. A build-time test checks
the module graph, as the archive's `cargo metadata` test did.

## 4. Technology choices and risks

No library is added without Ivan's approval, except [pyrlyn/tessera](https://github.com/pyrlyn/tessera) for the
Terminal UI and [pyrlyn/kwa](https://github.com/pyrlyn/kwa) for WebAssembly plugins, which are required. K0
produces the dependency list with one reason per entry; until it is approved the modules use only the Kotlin
standard library, plus those two. Candidates for everything else, in order of preference: code already in
`pyrlyn/packages` (`kotlin-kit`: CLI, TOML, YAML, HTTP, SQLite, processes; `kotlin-snapshot`; `shared-settings`),
then kotlinx libraries (coroutines, serialization), then third-party libraries.

| Area | Approach | Risk | Mitigation |
|---|---|---|---|
| Async | Kotlin coroutines; the core is a pure reducer driven by one coroutine per session | Cancellation of child processes and HTTP streams on interrupt (`Esc`) | Port the archive's interrupt and kill-path tests first (T38.2, T57.5, T62.6) |
| HTTP and SSE | Shared HTTP interface with platform engines (Darwin, curl, WinHTTP) | Streaming, TLS and proxy behaviour differ per engine; Windows engine maturity | Replay cassettes from the archive as the contract; a live smoke test per OS gated on a key |
| Processes and PTY | `posix_spawn`/`forkpty` through cinterop; ConPTY in a job object on Windows | Kotlin/Native has no process API; signal handling | One `:sandbox` process layer with tests for trees, timeouts and output caps |
| Sandbox | Seatbelt via `sandbox-exec`, bubblewrap, Landlock plus seccomp through cinterop | Kernel feature detection; seccomp filter construction without a library | Port the archive's sandbox escape tests; `doctor` reports what is enforced |
| SQLite | Bundled SQLite amalgamation with FTS5 through the shared driver | Migrations and concurrency (WAL, locks between cox processes, archive P16) | Schema snapshot test; the archive's store tests as fixtures |
| Vector memory | Decided by measurement in K4: SQLite FTS5 plus an embedded vector index vs no vectors | The archive never merged vector memory (#488 draft, #503 benchmark only) | Gate doc with the #503 numbers; zero model cost by default (archive P10) |
| TUI | The Terminal UI MUST be built on [pyrlyn/tessera](https://github.com/pyrlyn/tessera), a Kotlin/Native TUI library (`tessera-core`, `tessera-terminal`, `tessera-ui`, `tessera-widgets`). cox `:tui` keeps the archive's TEA design, inline viewport and per-state snapshots on top of tessera; it does not reuse rtok-kotlin's `libs/tui` and does not grow a second toolkit | tessera ships only macOS and Linux targets (`macosArm64`, `macosX64`, `linuxX64`, `linuxArm64`) with a POSIX termios backend; it has no `mingwX64` target, no Windows console or ConPTY backend, and no screen-reader or reduced-motion accessibility layer | Those gaps are tasks for tessera, not a custom TUI stack in cox. Snapshot every state; port the archive's terminal-capability probe (P23) onto tessera-terminal's capability detection |
| WASM plugins | WebAssembly plugins MUST be hosted on [pyrlyn/kwa](https://github.com/pyrlyn/kwa), the Kotlin WebAssembly runtime built on Kotlin/Native. Do not adopt another WASM engine, a `kotlin-wasm` host interface, or a separate native engine adapter | kwa executes WebAssembly 2.0 modules (without SIMD) and has WASI preview 1, but has no exception handling or WasmGC (Kotlin guests) and no cross-thread interrupt; the archive budget is at most 50 ms warm start per plugin, and extism-built plugins use host functions and exceptions | K7 begins with a kwa readiness check. Missing pieces (execution, WASI, the host embedding API, the 50 ms budget) become issues in pyrlyn/kwa, not a second runtime in cox. Benchmark the archive's plugin fixtures before freezing ABI `api = 1` |
| Tree-sitter | Vendored C grammars through cinterop (as rtok-kotlin does) | Build time and binary size | Only the grammars the archive shipped (bash, rust, typescript, python, go) |
| FFI to desktop | Kotlin/Native Apple framework; C ABI for Windows and Linux | Kotlin/Native export ergonomics, threading across the boundary, binary size | One narrow, message-based bridge (patches in, intents out), the same shape as the archive's `TimelinePatch` |
| Keyring | Security.framework, libsecret, Windows Credential Manager | Three native APIs | One interface with an env-var fallback, never printing secrets |
| Footprint | Release binaries with size and start-time budgets | Kotlin/Native binaries are larger and start slower than Rust | Measure from K1 on; publish numbers like the archive's lean profile (P30) |

## 5. Engineering rules

- Tools through mise: JDK, Kotlin, Gradle (pinned with the wrapper), Python and uv for scripts and evals, CUE.
  `mise.toml` is the only place a tool version lives.
- CUE is the primary CI language: the CI configuration is generated from CUE and checked for drift, as in
  `pyrlyn/infra`. No CI is configured in this repository yet; it arrives in K0.
- detekt and ktlint run in `./gradlew check` and in CI, with no baseline for new code.
- No magic numbers: limits, timeouts and budgets are named constants or config keys (detekt `MagicNumber` on).
- Every bug is fixed together with a test that fails without the fix.
- Scripts are Python. Tests never touch the network or need an API key (D12).
- English everywhere in the repository. Every change goes through a pull request; squash merges only.

## 6. Native UI embedding with Weft

**Status: Deferred.** Ivan decided not to include K9 in this iteration
([issue #112](https://github.com/pyrlyn/cox/issues/112) is closed with "do not include in this iteration").
The design below is kept so it can be resumed later. Desktop work in K10 does not wait on this section.

The archive met the problem at the edge: a plugin that produces UI (Weft's cox plugin, an agent authoring screens
in Weft markup) could return a screen only as text or as a sandboxed static HTML page in the desktop's plugin
canvas (archive P33, T33.47, A156, `docs/design/plugin-canvas.md`). The desktop itself was two separate native code
bases (SwiftUI over UniFFI, a planned WinUI 3 client) with their own view code.

In the rewrite, Weft ([pyrlyn-archive/weft](https://github.com/pyrlyn-archive/weft): "an open format for describing
user interfaces that AI agents can read, write, validate and patch") becomes cox's own rendering format:

1. `:weft` models a Weft tree (strict XML subset plus its canonical JSON form), validates it against a component
   catalog and applies patches addressed by stable ids. Roles and states follow WAI-ARIA; design values follow
   DTCG design tokens, which the archive's desktop already used.
2. The agent can read and control it: tools to read the current screen tree, patch it, and act on it (focus, type,
   press, submit), all through the permission engine and logged as events, so a screen is testable without pixels.
3. Native renderers embed it: macOS (AppKit or SwiftUI host over the Kotlin/Native framework), Windows (WinUI or
   Win32 over the C ABI) and Linux (GTK 4 through cinterop). A renderer only maps Weft components to native
   controls; state and logic stay in Kotlin.
4. cox's own desktop panels (transcript, approvals, review, settings) are described in Weft too, so the same tree
   drives every platform and the agent can inspect cox's UI the way it inspects a plugin's.
5. Untrusted content stays untrusted: plugin and model screens render with no network and no script, behind a
   grant line, as the archive's canvas guards required.

When K9 is taken up, it opens with a gate doc that picks the renderer technology per platform and the subset of Weft supported first. It does not start during K5.

## 7. Milestones

Each milestone opens with a one-page design doc and closes when its exit check passes. Milestones K1-K8 are mostly
parity with archive `main`; K9 (Deferred) and K10-K11 add what the archive lacked.

| Milestone | Scope | Archive phases it covers | Exit check |
|---|---|---|---|
| K0 Foundation | Gradle KMP skeleton, mise toolchain, CUE-generated CI, detekt and ktlint, module graph test, dependency approval list, AGENTS.md | P0, P19, P32, P49, P61 (goals only) | `./gradlew check` green for all targets on a Mac and on Linux CI |
| K1 Protocol and core loop | `:protocol`, `:core` reducer, scripted provider, rollouts, resume, interrupt | P2, P9 (routing core) | Archive scripted-session scenarios pass offline |
| K2 Providers | HTTP plus SSE, Anthropic Messages, OpenAI Responses and Chat, Gemini, replay cassettes, caching, thinking, images, model catalog | P1, P38, P39, P40 | Archive cassettes replay byte-for-byte on all targets |
| K3 Tools, permissions, sandbox | Core eight tools, `edit` and `apply_patch`, `bash` with PTY, grep and glob, path confinement, permission engine, compound commands, sandbox per OS, security fixes as tests | P3, P4, P22, P36, P62, P64, P69 | Archive security and confinement regressions ported and green |
| K4 Storage, archive, memory | SQLite schema, ledger, tool-output archive and `expand`, FTS5, checkpoints and rewind, concurrent sessions, memory, vector memory gate | P10, P16, P26 | `cox stats` and archive store tests at parity |
| K5 Surfaces | CLI (`doctor`, `config`, `stats`, `sessions`), `run -p` (text, json, stream-json, `--json-schema`), MCP client and server, ACP, app server, run targets | P6, P11, P17, P47, P48, P55, P68 | Output fixtures for `run -p`; ACP and MCP conformance tests |
| K6 TUI | Terminal UI on [pyrlyn/tessera](https://github.com/pyrlyn/tessera): terminal probe, TEA state, inline viewport, themes, composer, diff view, approvals, git status, accessibility. Windows terminal support and accessibility gaps are work for tessera | P5, P14, P15, P18, P23-P25, P27, P29, P46 | A snapshot for every archive screen state |
| K7 Extensions and plugins | Claude Code and Codex compatibility, hooks, skills, WASM plugin host on [pyrlyn/kwa](https://github.com/pyrlyn/kwa), ABI `api = 1`, plugin distribution, Jev, external and cloud agents, Kerf IDE contract. K7 begins with a kwa readiness check; missing kwa pieces become kwa issues ([k7-extensions.md](design/k7-extensions.md#kwa-readiness-k7a)) | P7, P21, P33, P35, P50, P53, P56, P67, P70 | Archive example plugins and a Claude Code setup work unchanged (the Kotlin example waits for kwa exception handling and WasmGC, decided 2026-12-05) |
| K8 Context economy, routing, subagents | Compaction, dedup, deferred tools, tiers and budgets, subagents, repo map, LSP diagnostics, worktrees, modes, token-saving work | P8, P9, P28, P34, P41-P45, P59, P65, P66 | A bench table with measured savings per mechanism |
| K9 Native UI embedding (Weft) — Deferred | `:weft`, agent read and control tools, renderers for macOS, Windows and Linux, plugin canvas successor. Deferred: not in this iteration ([#112](https://github.com/pyrlyn/cox/issues/112) is closed) | P33 (T33.47), new | An agent reads, patches and drives one Weft screen on all three OSes in tests |
| K10 Desktop clients | macOS, Windows and Linux clients over `:bridge`, with the archive's M1-M3 feature set. K10 does not depend on deferred K9; Weft-based panels wait until K9 is taken up | P37, P51, P52, P54, P58, P60, P63 | A daily-driver session on each OS |
| K11 Release, Windows parity, quality | Packaging and signing (Homebrew, Sparkle, Windows installer), Windows core parity, OTLP, i18n, footprint and performance budgets, evals, beta definition of done | P12, P13, P20, P30, P31, P57 | The archive's v0.1 definition of done (its section 4) holds on all three OSes |

Order: K0, then K1 and K2 together, then K3 and K4, then K5 and K6, then K7 and K8, then K10 and K11. K9 (Weft) is
Deferred and is not started during K5 or required before K10.

## 8. How tasks are tracked

- Every archive phase is one issue. A phase that is done in the archive is a closed issue labelled `status:done`
  with its card checklist; the rewrite still has to re-implement it in the milestone named in the issue.
- Work the archive left open (todo cards, open pull requests, open issues) is an open issue labelled
  `status:todo`, linking the archive source.
- Work the rewrite needs that the archive never had is labelled `status:new`.
- Area labels (`area:*`) say which module a task touches; milestones K0-K11 are the phases above.
- [tasks.md](tasks.md) lists every issue grouped by status.
