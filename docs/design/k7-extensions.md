---
title: "K7 Extensions and plugins"
tags:
  - cox
  - spec
---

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
| K7a | This design, the kwa readiness check, the decisions below | [#156](https://github.com/pyrlyn/cox/pull/156) |
| K7b | The readiness benchmark: kwa pinned as an included build, the plugin fixtures from a saved script, decode, validate, instantiate and call times against the budgets | [#159](https://github.com/pyrlyn/cox/pull/159) |
| K7c | Claude Code compatibility (`:ext`): `AGENTS.md` and `CLAUDE.md` instruction files, front matter, skills, slash commands, agent definitions, hooks, Claude Code's `settings.json`; no WASM | [#158](https://github.com/pyrlyn/cox/pull/158) (instruction files, front matter, skills, commands, agents) and [#160](https://github.com/pyrlyn/cox/pull/160) (hooks and settings) |
| K7i | `:plugin-api`: the `plugin.toml` manifest, the ABI `api = 1` payloads, the UI widget tree and capability names, with drift tests against the archive's schemas | [#157](https://github.com/pyrlyn/cox/pull/157) |
| K7k | `:plugin-host` on kwa: the extism kernel ABI (`extism:host/env`), the call sequence, one worker per plugin, deadlines through gas | [#161](https://github.com/pyrlyn/cox/pull/161) |
| K7h | The cox host functions (`cox:host/v1`, `cox:desktop/v1`): capability checks, kv, context, notices, `cox_http`, and the seams for tool and model calls | [#162](https://github.com/pyrlyn/cox/pull/162) |
| K7g | Discovery, package digest, grants, WASI mounts, update, rollback and remove | [#164](https://github.com/pyrlyn/cox/pull/164) |
| K7d | The adapters: hooks, tools, provider, event tap, advisor, UI render | [#165](https://github.com/pyrlyn/cox/pull/165) (the hook seam, hooks, tools and loading); [#166](https://github.com/pyrlyn/cox/pull/166) (the provider, event tap, advisor and the late-bound tool and model calls); [#167](https://github.com/pyrlyn/cox/pull/167) (the terminal surface name and the widget renderer); [#170](https://github.com/pyrlyn/cox/pull/170) (the UI contributions in the terminal and plugin management) |
| K7e | External agents from plugins (archive P35) and Cursor Cloud Agents as a background-task backend (P56) | [#169](https://github.com/pyrlyn/cox/pull/169) (external agents from plugins); [#171](https://github.com/pyrlyn/cox/pull/171) (`:cloud-agents`) |
| K7u | Distribution: install from git or a URL under the same digest and grant checks (P53) | [#168](https://github.com/pyrlyn/cox/pull/168) |
| K7j | Jev, the first real plugin again (P21) | [#172](https://github.com/pyrlyn/cox/pull/172) |
| K7f | The Kerf IDE contract: manifest tables and permission classes (P70, archive T380) | [#163](https://github.com/pyrlyn/cox/pull/163) |
| K7x | All of the above in one tree and the exit check ([[#Exit check (K7x)\|below]]) | this pull request |

K7c needs no WASM and runs in parallel with K7b. K7i is pure Kotlin and can start alongside K7b too. The host
slices (K7k, K7h, K7g, K7d) follow K7b's numbers.

## Exit check (K7x)

K7x merges every K7 pull request into one tree: main (K7a, K7b, K7c, K7i and K7k), K7h, K7g, the four K7d pull
requests, K7j, K7e (both parts), K7u and K7f. The exit check in [plan.md](../plan.md) is "archive example plugins
and a Claude Code setup work unchanged"; the Kotlin example waits for kwa's exception handling and WasmGC, as decided
on 2026-12-05. It was run on 2026-12-05 on macOS arm64, through real `cox` lines over a scratch home and a scratch
repository (never the real `~/.cox` or `~/.claude`): `K7ExitCheckTest` and `K7ClaudeCodeSetupTest` in `:cli` run
them in process, and the pull request carries the same lines run with the linked binary.

| Part | What ran, as the archive's own tests and docs use it | Tests | Result |
|---|---|---|---|
| Rust example (`example`) | `plugin install --yes`, `enable --yes`, two headless `run -p` (the second `--resume`): its `PostToolUse` hook counts the failed `read` in its kv, `failed tool calls: 1` then `2` across the processes; `plugin list --json` shows its declared events, hooks, kv and UI | `K7ExitCheckTest`, `PluginSessionTest` | pass |
| Go example (`example-go`, WASI) | the same lines and the same counts, under WASI | `K7ExitCheckTest`, `PluginSessionTest` | pass |
| Surfaces example (`glance`) | install and grant; in the terminal its status segment, `/glance:glance` and the key `g`, each answered with the count, and the grant dialog's yes; on a headless run every UI part dropped with one notice | `K7ExitCheckTest`, `TuiPluginsRunTest` | pass on the terminal; the desktop is K10's |
| Jev (`jev`) | the `risk` and `route` advisors over a stand-in for api.typesafe.ai, the host-added bearer, the plugin-priced usage row, the budget, 401, 529 and three failures, the `[providers.typesafe]` table; `cox doctor` names the plugin serving `typesafe` and its models | `JevRiskRunTest`, `JevRouteRunTest`, `JevFailureRunTest`, `K7ExitCheckTest` | pass |
| Cursor (`cursor`) | install with the grant line `agent:cursor agent acp key=CURSOR_API_KEY`; the command resolved and wrapped by the sandbox, left out with a warning when `agent` is not on `PATH` | `K7ExitCheckTest`, `PluginAgentsSessionTest`, `ExternalAgentsTest`, `AcpAgentTest` | partial: nothing dispatches to `agent(preset: "cursor")` until K8, and the doctor has no `external agent` row |
| Cursor Cloud (`cursor-cloud`) | install with the `cloud-agent:` grant line; the driver installed when `CURSOR_API_KEY` is set, a warning when not; the client over the archive's recorded run | `K7ExitCheckTest`, `PluginAgentsSessionTest`, `CloudAgentsTest`, `CloudClientTest` | partial: dispatch as a background task is K8's |
| Claude Code setup | `~/.claude/CLAUDE.md`, the repository's `AGENTS.md` and `CLAUDE.md` in the system prompt; `~/.claude/settings.json`'s allow and hooks applied, the repository's allow and hook command ignored with the guard's warning and its deny applied; a `.claude/skills` skill in the index and loaded by `skill`; `Stop` and `PostToolUse` hooks fire | `K7ClaudeCodeSetupTest` | pass, with the gaps below |

So the exit check passes for the example plugins, Jev and a Claude Code setup, and is partial for the two agent
packages, whose dispatch is K8's.

### Gaps

- External and cloud agents are assembled, checked and installed on the session, but nothing dispatches to them:
  `agent(preset: …)`, background tasks and their approvals are K8 (the archive's `external_agents_cursor.rs` and
  `cloud_agents.rs`).
- `cox doctor` has no `external agent <name>` row (archive T35.8, `doctor.rs::check_external_agent`), which the
  Cursor guide shows.
- A hook's matcher is compared with cox's own tool names, as the archive did, so Claude Code's `Write` or `Bash`
  never match cox's `write` or `bash`; permission rules do map those names (`Permission.canonicalTool`). A setup's
  hooks without a matcher, or with cox's names, fire. Whether matchers should take Claude's names too is Ivan's call.
- File slash commands are listed in the terminal and not run, as in the archive (K7c); agent definitions are read,
  and the `agent` tool runs them ([[k8-subagents|K8 Subagents]]).
- A plugin package's `[[skills]]` and `[[agents]]` are not merged into the session (the archive's
  `granted_plugin_skill_is_loaded_by_the_skill_tool` and `granted_plugin_agent_is_dispatchable`); none of the six
  fixtures has one.
- The doctor lists a plugin's own `[[models]]` ids; the archive listed the catalog rows sourced from it, which
  differ only when a row loses a conflict.
- `linked_span_with_osc8` is corrected in the screen ledger (`OSC8_AT_FLUSH`), as Ivan decided on 2026-12-05.
- Windows waits for kwa's `mingwX64` ([kwa#16](https://github.com/pyrlyn/kwa/issues/16)); the Kotlin example for
  [kwa#13](https://github.com/pyrlyn/kwa/issues/13) and [kwa#14](https://github.com/pyrlyn/kwa/issues/14).

### What the merges joined

- `Session.plugins` holds both K7j's grant asks and K7e's agents; the warnings and the asks travel together as
  `PluginReport`, which keeps `SessionPlugins` within detekt's parameter limit. The plugin session tests keep K7e's
  shared `machine` and `run` and K7j's surface, as a `Rig`.
- K7u and K7f branched before most slices had pull requests; their older copies of the plugin-host build file, the
  benchmark and the design notes gave way to this tree's, with their own additions kept.
- K7u's downloader now runs over K7d's `KitTransport.withoutRedirects()` and follows up to ten redirects itself,
  each only to https, as the archive's `https_redirects` did (`ArchiveRedirectsTest`; the relative `Location` is
  resolved by Ktor's URL builder, `redirectTarget`).
- K7h's `GrantedLines` is K7g's `EffectiveGrants` in the session's plugin assembly (`PluginAssembly.load`), and
  `PluginKv`'s quotas are the store's `KV_VALUE_LIMIT` and `KV_PLUGIN_LIMIT`.
- Migrations: K7g's `3.sqm` and K7e's `4.sqm`; no other slice adds one, so the numbers do not collide.
- The doctor gained the archive's `provider <name>` rows for plugin-served sections and a granted plugin's models.

### Gates

`mise exec -- ./gradlew check ktlint detekt checkToolchainPins checkSourcesTracked checkModuleGraph --console=plain`:
`BUILD SUCCESSFUL` after the last change, every test passing, none skipped: 1893 on the JVM and 2494 natively
(macosArm64), of them `:cli` 46 and 216 (the exit check's 7 and 1 among them). `mise run fixtures:check` and
`mise run scripts:test` (112 tests) pass. Linux runs in CI; Windows has no plugins until kwa builds there.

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

## Readiness benchmark (K7b)

K7b measures the archive's plugins on kwa before any host code is written. The verdict: **kwa meets every
budget for the Rust plugins, with a wide margin. The Go plugin starts within budget but misses the per-call
budgets.** No conditional kwa gap needs filing.

### Ported

- kwa is pinned in `data/shared-builds.json` at `main` `0e1977c9`, like tessera, and resolved as
  `pyrlyn.kwa:runtime`. Its Kotlin 2.4.21 build links into cox's Kotlin 2.5.0 build; neither version moved.
- `:plugin-host` is new. Only its macOS and Linux source sets depend on kwa, and the module keeps every target.
- `scripts/plugin_fixtures.py` (`mise run fixtures:plugins -- <archive checkout>`) builds six plugins from the
  archive at `1e4aa23` with Rust 1.99.0, TinyGo 0.43.0 and wasm-tools 1.263.0 from mise. It writes them to
  `fixtures/plugins/<package>/` with `checksums.json`. `mise run fixtures:check` compares the checksums and
  needs none of those tools. All six built: `example` 267 KiB, `surfaces` 231 KiB, `jev` 413 KiB, `cursor`
  140 KiB, `example-go` 1020 KiB, `cursor-cloud` 214 bytes.
- The harness lives in `:plugin-host`'s POSIX tests. It has a minimal extism kernel in Kotlin (blocks, `load_*`
  and `store_*`, input, output, error, `config_get` and `var_get` returning nothing), `cox:host/v1` and
  `cox:desktop/v1` stubs that answer `{"Ok":null}`, and WASI with a manual clock and seeded random for the Go
  plugin. `check` runs the fast correctness tests: every fixture starts with and without gas, every exported call
  succeeds, and the example plugin's status counts 16 turns and one failed tool. `mise run bench:plugins` links
  the same code as a release executable and prints the tables below.

### Method

The payloads are the archive's `crates/cox/examples/plugin_bench.rs` payloads: a batch of 16 `turn_started`
events, a `status.right` render, and a failed-tool hook. A **cold start** decodes, validates, instantiates (with
WASI's or the reactor's set-up) and runs `cox_init`. A **warm start** instantiates and runs `cox_init` from a
module the host already decoded and validated. Each start runs 20 times after 3 warm-ups. Each call runs 1000
times after 50 warm-ups on one instance, which keeps its state, with gas off and with gas on (10^10 per call).
The second `cox_init` row is the same call again, without the compile of the functions it touches. Times are
median / p95 in ms.

The machine was an Apple M3 Max with 64 GiB, macOS, `macosArm64` release build. Other agents' builds kept the
load average at 14–32 during the run, so the numbers are an upper bound.

| Module | KiB | Gas | Decode | Validate | Instantiate | `cox_init` | Cold start | Warm start |
|---|---:|---|---:|---:|---:|---:|---:|---:|
| example.wasm | 267 | off | 3.472 / 3.749 | 6.194 / 6.471 | 0.916 / 1.126 | 1.374 / 1.424 | 12.092 / 12.806 | 1.439 / 1.504 |
| example.wasm | 267 | on | 3.532 / 3.653 | 6.350 / 6.600 | 0.654 / 1.167 | 1.425 / 1.477 | 12.143 / 12.527 | 1.491 / 1.547 |
| surfaces.wasm | 231 | off | 2.896 / 3.169 | 5.240 / 5.410 | 1.044 / 1.090 | 1.231 / 1.929 | 10.406 / 10.492 | 1.312 / 1.336 |
| surfaces.wasm | 231 | on | 2.897 / 2.946 | 5.253 / 5.320 | 1.062 / 1.089 | 1.252 / 1.280 | 10.473 / 10.638 | 1.311 / 1.353 |
| jev.wasm | 413 | off | 5.563 / 6.824 | 9.890 / 11.493 | 0.968 / 1.826 | 1.205 / 2.548 | 18.071 / 20.290 | 1.132 / 2.322 |
| jev.wasm | 413 | on | 5.587 / 6.277 | 9.921 / 10.064 | 0.798 / 1.808 | 1.188 / 2.480 | 17.948 / 18.593 | 1.151 / 2.635 |
| cursor.wasm | 140 | off | 1.525 / 1.637 | 2.962 / 3.047 | 0.021 / 0.025 | 1.363 / 1.429 | 5.879 / 5.986 | 1.293 / 1.569 |
| cursor.wasm | 140 | on | 1.528 / 1.684 | 3.042 / 3.383 | 0.021 / 0.026 | 1.454 / 1.539 | 6.064 / 6.632 | 1.496 / 1.826 |
| example_go.wasm | 1020 | off | 17.466 / 19.457 | 26.537 / 27.807 | 1.510 / 1.621 | 10.591 / 11.278 | 55.891 / 59.420 | 11.563 / 13.049 |
| example_go.wasm | 1020 | on | 16.138 / 18.655 | 26.459 / 30.149 | 1.604 / 1.767 | 11.158 / 12.258 | 56.616 / 60.037 | 11.978 / 12.536 |
| cursor-cloud plugin.wasm | 0 | off | 0.002 / 0.003 | 0.002 / 0.002 | 0.005 / 0.017 | 0.002 / 0.003 | 0.014 / 0.025 | 0.004 / 0.007 |
| cursor-cloud plugin.wasm | 0 | on | 0.002 / 0.003 | 0.002 / 0.002 | 0.002 / 0.004 | 0.003 / 0.004 | 0.011 / 0.014 | 0.005 / 0.007 |

| Module | Call | Gas off | Gas on | Host calls | Gas (Wasm instructions) |
|---|---|---:|---:|---:|---:|
| example.wasm | `cox_init` again | 0.058 / 0.066 | 0.062 / 0.071 | 83 | 23403 |
| example.wasm | `cox_on_event` | 0.310 / 0.351 | 0.297 / 0.351 | 98 | 127386 |
| example.wasm | `cox_render` | 0.021 / 0.025 | 0.022 / 0.025 | 29 | 9175 |
| example.wasm | `cox_hook` | 0.089 / 0.108 | 0.094 / 0.110 | 63 | 33085 |
| surfaces.wasm | `cox_init` again | 0.072 / 0.079 | 0.075 / 0.083 | 76 | 29843 |
| surfaces.wasm | `cox_render` | 0.021 / 0.025 | 0.022 / 0.028 | 30 | 8464 |
| jev.wasm | `cox_init` again | 0.035 / 0.043 | 0.036 / 0.045 | 43 | 14820 |
| cursor.wasm | `cox_init` again | 0.039 / 0.044 | 0.042 / 0.046 | 43 | 14564 |
| example_go.wasm | `cox_init` again | 6.267 / 7.279 | 6.718 / 7.334 | 64 | 405606 |
| example_go.wasm | `cox_on_event` | 8.429 / 9.165 | 9.091 / 9.929 | 99 | 1584091 |
| example_go.wasm | `cox_render` | 6.208 / 6.881 | 6.656 / 7.993 | 24 | 3972933 |
| example_go.wasm | `cox_hook` | 7.066 / 7.803 | 7.625 / 8.857 | 63 | 852622 |
| cursor-cloud plugin.wasm | `cox_init` again | 0.000 / 0.002 | 0.000 / 0.001 | 4 | 16 |

A host function round trip, measured as the same guest loop with and without the call, costs 130 ns. It was
163 ns at a lower load and 668 ns at a load of 43.

### Verdict against the budgets

| Budget (archive `docs/design/plugins.md`) | Rust plugins | Go plugin |
|---|---|---|
| Warm start ≤ 50 ms per plugin | 1.1–1.5 ms median, ≤ 2.6 ms p95: met | 11.6–12.0 ms median: met |
| `cox_on_event`, batch of 16, p50 ≤ 1 ms | 0.30–0.31 ms: met | 8.4–9.1 ms: missed |
| `cox_render`, p95 ≤ 5 ms | 0.025–0.028 ms: met | 6.9–8.0 ms: missed |
| `cox_hook`, p95 ≤ 5 ms | 0.11 ms: met | 7.8–8.9 ms: missed |

The archive measured the example plugin on Wasmtime at 0.12–0.17 ms for events, 0.09–0.51 ms p95 for render and
0.38–0.72 ms p95 for the whole hook round trip. kwa is within a factor of two to three on events and faster on
render. Gas costs 0–8 %. A cold start, decode and validation included, stays under 20 ms for every Rust plugin.
For the Go plugin it is 56 ms, which the host avoids by keeping decoded modules.

The Go plugin's cost is its own code, not the host. A call runs 0.85–4 million Wasm instructions where the Rust
plugins run 8–130 thousand, with about as many host calls. The count also grows with the guest's heap: an
earlier run without the second `cox_init` measured `cox_render` at 2.2 million instructions and 3.1 / 3.6 ms,
under budget, and `cox_hook` at 4.0 / 4.6 ms. TinyGo's garbage collector runs inside the calls, so a Go plugin's
latency depends on how long it has been running.

### The conditional kwa gaps

- **Reusing compiled code across stores: not needed.** kwa compiles a function on its first call in each
  instance. The first `cox_init` in a new instance takes 1.2–1.5 ms for the Rust plugins and 10.6 ms for Go. The
  same call again takes 0.04–0.08 ms and 6.3 ms, so compiling is most of a Rust plugin's warm start. Even so, the
  warm start is 30 times under budget.
- **Published start-up numbers for a realistic module: not needed.** The tables above are those numbers for
  modules of 140 KiB to 1 MiB. cox does not depend on kwa publishing them.
- **A host-function form that allocates less: not needed now.** At 130–160 ns per call, host calls are about
  18 % of a Rust render (29 calls in 21 µs) and 4 % of an event batch. Both are far within budget. The extism
  PDK reads and writes every block 8 bytes per host call, so a 100 KiB payload costs about 12,800 calls, or
  roughly 2 ms each way. K7k should measure large tool results before this is filed.

kwa's own build has one bug at `0e1977c`: its shared `nativeMain` metadata does not compile
(`HostFileSystem.kt:134`, "numbers with different bit widths" for `mkdir`'s mode). kwa's `./gradlew
:runtime:compileNativeMainKotlinMetadata` fails standalone, so this is not a clash with cox's Kotlin.
`:plugin-host` avoids it by depending on kwa only in `macosArm64Main` and `linuxX64Main`, which compile against
kwa's platform klibs.

### Differences from the archive

- The archive ran its plugins on Wasmtime with extism's own kernel module. The benchmark runs them on kwa's
  interpreter with a Kotlin stand-in for the kernel; K7k writes the real one.
- The cursor-cloud fixture was WAT text. The script converts it to a binary with wasm-tools, because kwa reads
  no text format ([kwa#17](https://github.com/pyrlyn/kwa/issues/17)).
- The Rust plugins lose their `name` section and the Go plugin is built with `-no-debug`. Both carried absolute
  build paths, which made the binaries differ per checkout. `jev.wasm` still differs between build folders,
  because cargo hashes the path of `cox-plugin-api`, which lies outside the plugins' workspace, into function
  order. `checksums.json` records the committed build.
- The archive's figures went through its session paths, with the plugin's kv store in a real `cox.db`, and its
  hook figure covers `PluginHooks::run` end to end. Here each figure is the export call alone, with stub host
  functions.
- The archive measured only the Rust example plugin. Here every plugin is measured, with gas on and off, and
  warm starts are measured for the first time.

### Left for later slices

- K7k: the extism kernel as cox ships it, the full call sequence, one worker per plugin and deadlines through
  gas. It also needs differential tests against extism's kernel and a measurement of large payloads.
- K7h: the real `cox:host/v1` functions in place of the stubs.
- Whether Go plugins keep the archive's budgets, or get their own, is left to K7d, where render deadlines are
  enforced.
- Windows waits for kwa's `mingwX64` ([kwa#16](https://github.com/pyrlyn/kwa/issues/16)).

## The host on kwa (K7k)

K7k ports the core of the archive's `crates/cox-plugin` at `1e4aa23` (`host.rs`, `limits.rs`, `error.rs`, the
`extism:host/env` half of `host_fns.rs`) onto kwa's host-function API. A plugin now loads from its manifest
and runs its real exports: the Rust example, surfaces, jev and cursor without WASI, and the TinyGo example with it.

### Ported

- `PluginLoader.load` takes a `:plugin-api` `PluginManifest` (or the text of `plugin.toml` on native targets),
  validates it, instantiates the module under its limits and checks for `cox_init`. Its failures are the archive's
  `PluginError` kinds and messages: `Manifest`, `Load`, `MissingExport`, `Timeout`, `OutOfMemory`, `Trap`,
  `Payload`, `Busy`, `Stopped`, plus `Unavailable`.
- The extism kernel, as extism 1.41.0 (the archive's version) defines it: bump allocation with reuse of freed
  blocks only when bumping would grow the memory, a split when 128 bytes or more are left over, and loads and
  stores past the memory that read 0 or do nothing. All 20 kernel exports are bound, and so are the runtime's
  built-ins: `config_get` (always empty), `var_get` and `var_set` (1 MiB store, 48 bytes counted per entry),
  `http_request` (always refused, as the archive allowed no hosts), and `log_*` with `get_log_level`. Any other
  `extism:host/env` import fails the load with extism's message.
- extism's call sequence: an export is callable only with no parameters and no result or one `i32`; a call sets the
  gas, resets the kernel, writes the input, calls the export and then reads, in extism's order, fuel, the error the
  guest set (it wins over a trap and over the return code), the trap or WASI exit, a non-zero return code, and
  the output. Runtime set-up runs `hs_init`, `__wasm_call_ctors` or `_initialize` as extism detects them.
- One worker per plugin (`PluginHost`): a control lane of 16 and an event lane of 256, control served first, calls
  to one plugin serialized, a full lane answering `Busy`, and `close` failing queued calls with `Stopped`.
  `init` and the typed `call` carry the ABI's JSON through `PluginExport`.
- The archive's limits: memory 16 MiB by default and at most 64, the call cap 200 ms by default; and the
  deadlines its callers used, as `Deadlines`, each cut to the plugin's call cap.
- The memory cap is kwa's store cap. The guest's `memory.grow` past it returns -1, and a module whose initial
  memory exceeds it does not load. The kernel's blocks get what is left of the cap after the guest's memory.
- WASI preview 1 links only when the manifest sets `wasi = true`, with no arguments, no environment and no
  directories. Mounts are K7g's.
- `HostFunctions` is the seam for `cox:host/v1` and `cox:desktop/v1`: an import takes the block at its argument
  and answers a new block, as the archive's `memory_get_val` and `memory_set_val` did. Each function gets the
  plugin id and the export being served. Until K7h fills them, `HostFunctions.stubs()` answers every one with
  `{"Err":{"kind":"failed","message":"`<name>` is not available in this cox"}}`: `cox_log`, `cox_notify`,
  `cox_kv_get`, `cox_kv_put`, `cox_kv_delete`, `cox_context`, `cox_invoke_tool`, `cox_model_call`, `cox_http`,
  `cox_output`, `cox_cancelled`, `cox_redraw` and `cox_desktop_notify`. A module importing any other name from
  those modules fails to link.
- On `mingwX64` and the JVM, `PluginLoader().available` is false and `load` fails with "plugins are not available
  on this platform yet".
- The K7b harness, with its stand-in kernel and stubs that answered `{"Ok":null}`, is gone. The fixture tests and
  `mise run bench:plugins` run on the code cox ships, with an in-memory kv filled through the seam. New guest
  modules in the tests cover a trap, `error_set`, a non-zero return, gas running out, the guest's and the
  kernel's memory caps, optional exports, an unknown kernel import, WASI and the seam.

### Deadlines as gas

kwa cannot stop a running call from another thread ([kwa#15](https://github.com/pyrlyn/kwa/issues/15)), so a
deadline becomes gas, as Ivan decided until #15 lands: 2,000,000 instructions per millisecond, with at least 1 ms.
The rate comes from the measurements below. A bare loop runs 1.6 million instructions per millisecond, so a
runaway loop stops at about 1.25 times its deadline. Real plugin code runs 60–540 thousand instructions per
millisecond, so a real call that is merely slow may run 4–33 times past its deadline before it stops. A call
that ran out of gas fails as `Timeout`.

| Deadline | Where | Gas |
|---|---|---:|
| 20 ms | `cox_render`, `cox_render_item` | 40,000,000 |
| 50 ms | `cox_on_event` | 100,000,000 |
| 200 ms | the default call cap; `cox_init` and every call without a shorter deadline | 400,000,000 |
| 500 ms | `cox_canvas_select` | 1,000,000,000 |
| 2 s | `cox_canvas` | 4,000,000,000 |
| 5 s | `cox_command`, `cox_key` | 10,000,000,000 |

Each deadline is first cut to the manifest's `call_ms` (200 ms by default), so the last three apply only to
plugins that raise it. Host functions are not metered: a host function that blocks is not stopped by gas.

### The real host path

Measured with `mise run bench:plugins` on the same M3 Max, `macosArm64` release, load average 6–9. Times are
median / p95 in ms. Starts run `cox_init` through a worker of its own; calls are timed on the instance alone
and through the worker, both metered as cox always meters them.

| Module | Decode | Validate | Instantiate | `cox_init` | Cold start | Warm start |
|---|---:|---:|---:|---:|---:|---:|
| example.wasm | 3.289 / 3.698 | 6.607 / 7.509 | 0.043 / 0.064 | 1.533 / 1.697 | 11.444 / 12.929 | 1.440 / 2.353 |
| surfaces.wasm | 2.643 / 3.226 | 5.389 / 5.510 | 0.034 / 0.057 | 1.283 / 2.870 | 9.540 / 10.857 | 1.295 / 2.298 |
| jev.wasm | 5.464 / 5.868 | 10.625 / 11.548 | 0.054 / 0.064 | 1.291 / 1.469 | 17.330 / 19.037 | 1.261 / 3.195 |
| cursor.wasm | 1.512 / 1.662 | 3.135 / 3.232 | 0.022 / 0.033 | 1.166 / 2.491 | 5.950 / 7.139 | 1.161 / 2.280 |
| example_go.wasm | 15.140 / 17.801 | 26.930 / 28.624 | 1.595 / 1.763 | 10.752 / 12.458 | 54.904 / 60.052 | 11.747 / 12.228 |
| cursor-cloud plugin.wasm | 0.003 / 0.004 | 0.002 / 0.004 | 0.002 / 0.015 | 0.019 / 0.024 | 0.028 / 0.045 | 0.026 / 0.036 |

| Module | Call | Instance | Through the worker | Gas (Wasm instructions) | Instructions per ms |
|---|---|---:|---:|---:|---:|
| example.wasm | `cox_init` again | 0.064 / 0.072 | 0.082 / 0.093 | 23403 | 364959 |
| example.wasm | `cox_on_event` | 0.310 / 0.344 | 0.321 / 0.388 | 127461 | 410557 |
| example.wasm | `cox_render` | 0.023 / 0.028 | 0.040 / 0.046 | 9175 | 386315 |
| example.wasm | `cox_hook` | 0.099 / 0.106 | 0.118 / 0.127 | 33083 | 333329 |
| surfaces.wasm | `cox_init` again | 0.072 / 0.080 | 0.092 / 0.119 | 29843 | 411394 |
| surfaces.wasm | `cox_render` | 0.022 / 0.027 | 0.042 / 0.048 | 8464 | 370010 |
| jev.wasm | `cox_init` again | 0.039 / 0.047 | 0.056 / 0.063 | 14820 | 376380 |
| cursor.wasm | `cox_init` again | 0.037 / 0.045 | 0.054 / 0.061 | 14564 | 387515 |
| example_go.wasm | `cox_init` again | 6.723 / 7.314 | 6.780 / 7.495 | 405342 | 60289 |
| example_go.wasm | `cox_on_event` | 9.089 / 10.459 | 9.094 / 10.028 | 4373534 | 481176 |
| example_go.wasm | `cox_render` | 6.649 / 7.385 | 6.663 / 7.171 | 3565302 | 536165 |
| example_go.wasm | `cox_hook` | 7.605 / 9.060 | 7.631 / 8.457 | 3929162 | 516646 |
| cursor-cloud plugin.wasm | `cox_init` again | 0.001 / 0.003 | 0.012 / 0.015 | 16 | 8350 |

The real kernel costs nothing measurable against K7b's stand-in: warm starts are 1.2–1.4 ms for the Rust plugins
and 11.7 ms for Go, and calls on the instance match K7b's gas-on column. The worker adds about 0.015 ms per call.
The verdict of K7b holds: the Rust plugins meet every budget, and the Go plugin misses the per-call ones. A bare
loop runs 1,612,000 instructions per millisecond, and a host function round trip costs 198 ns at this load.

### Differences from the archive

- Deadlines are gas, not a watchdog that interrupts the call (above).
- The memory cap covered extism's kernel and the guest together. kwa caps the guest's memory alone, and the
  kernel takes what is left of the cap. A guest `memory.grow` past the cap returns -1 to the guest, as
  WebAssembly specifies, and kwa gives the host no hook for it, so only the kernel's own allocations fail as
  `OutOfMemory`; a guest that cannot grow usually fails its call as `Trap`.
- The worker is the IO pool limited to one call at a time per plugin, not a thread of its own: closing a
  dedicated Kotlin/Native thread waited up to a second for it to wake. `close` does not wait for a running call,
  which finishes within its gas and answers its caller.
- Runtime set-up runs when the module loads, where extism ran it lazily before the first call.
- `stop` and `is_stopped` (plugin remove) are not ported; they come with K7g.
- The archive's example plugins read their kv in `cox_init`, so with the stubs alone their `cox_init` fails until
  K7h; the tests fill the kv through the seam.
- The test modules are WebAssembly bytes in Kotlin, with their WAT in the KDoc, rather than outputs of the fixture
  script: kwa reads no text format, and they are small enough to review.
- kwa's shared `nativeMain` metadata still does not compile (its `HostFileSystem.kt` uses the platform-width
  `mode_t` in shared code, [kwa#18](https://github.com/pyrlyn/kwa/issues/18)), so the kwa-backed code lives in
  `src/kwaMain` and is added to both `macosArm64Main` and `linuxX64Main`.

### Left for later slices

- K7h: the real `cox:host/v1` and `cox:desktop/v1` functions in place of the stubs, and the measurement of large
  payloads (tool results through `cox_invoke_tool`) that decides the cheaper host-function form.
- K7g: discovery, digests, grants, WASI mounts, update and remove (`stop`).
- K7d: the adapters, which pick each export's deadline from `Deadlines` and decide the Go plugins' budgets.
- Differential tests against extism's own kernel; the kernel here follows extism's source and its documented
  behavior.
- A wall-clock deadline once kwa can interrupt a call ([kwa#15](https://github.com/pyrlyn/kwa/issues/15)), and
  Windows once kwa builds there ([kwa#16](https://github.com/pyrlyn/kwa/issues/16)).

## The host functions (K7h)

K7h ports the archive's `hostfn.rs`, `context.rs` and the `cox_http` half of `net.rs` at `1e4aa23`. `HostEnv` holds
one plugin's id, surface, capability lines and session seams, and `HostEnv.functions()` fills every K7k stub.

### Ported

- Every import of ABI v1 answers `{"Ok": value}` or `{"Err": AbiError}` and never traps. Each one checks the
  same capability line, in the same order, as the archive did:

  | Import | Check |
  |---|---|
  | `cox_log` | none; any export; 20 lines a second, then one `warn` line with the count dropped |
  | `cox_notify` | not in a render; level capped at `warn`; 16 waiting, then "too many notices" |
  | `cox_desktop_notify` | the desktop surface first (`NotOnThisSurface`), then `desktop.notify`, then not in a render; text cleaned, 2 buttons, 4096 bytes, one per 10 seconds, 4 held until the app listens |
  | `cox_kv_get`, `cox_kv_put`, `cox_kv_delete` | `kv`, then not in a render; keys up to 256 bytes; values 64 KiB, the plugin 1 MiB |
  | `cox_context` | `context`; allowed in a render |
  | `cox_output`, `cox_cancelled` | only in `cox_tool_call`; with no call bound, `cancelled` is true |
  | `cox_invoke_tool` | only in `cox_on_event`, `cox_command`, `cox_key` or `cox_tool_call`; then `invoke:<tool>`; never the plugin's own tool, never with a `hooks:` line |
  | `cox_model_call` | not in a render; `model:code` or `model:cheap`, the tier clamped to the grant; the plugin's own provider is `NotInThisContext` |
  | `cox_http` | not in a render; a provider host only from `cox_provider_stream` while its section is active; then `net`, then `net:<host>` |

- The render-like exports are `cox_render`, `cox_render_item`, `cox_canvas` and `cox_canvas_select`.
- Replies match the archive byte for byte. An `Ok` value was a `serde_json::Value`, so object keys are written in
  byte order at every depth; an `AbiError` starts with `kind`. Kv values are stored as the same compact JSON.
- Plugin text that leaves the host (notices, desktop notices, log lines) is sanitized and scrubbed. The context
  snapshot is redacted when it is read, over the assembled text.
- `SessionContext` folds the session's events as `context.rs` did: session, cwd, tier and model of the main
  turn, usage totals, the last 50 items, the todo list of the last successful `todo` call, and compactions.
- `initInput` is `init_input_on_surface`: the plugin's config table and the capability tables its surface can
  use.
- `cox_http` checks the URL and the request as `net.rs` did: http and https only, a plain ASCII host, no `Host`
  header, valid header names and values, a 1 MiB response cap (declared or streamed), a 30 s limit, redirects
  answered rather than followed, and the provider section's key added by the host, never seen by the guest.
- The fixture tests and the benchmark load each archive plugin with the real functions, granted what its
  manifest asks for, over a scratch kv with the archive's quotas. The example plugins keep their counters in it.
- New tests port the archive's `hostfn.rs` and `context.rs` tests with exact replies, call each function directly
  and through a guest, and run `cox_http` over the scripted transport.

### The seams

| Seam | Default | Filled by |
|---|---|---|
| `GrantedLines` | `GrantedLines.MANIFEST`: every line the host functions check, as the manifest asks, spelled as `grant::capability_list` spelled them | K7g, from the user's grants |
| `PluginKv` | none, so every kv call is `NotGranted("kv")` | K7g, from the store's `plugin_kv` |
| `ToolInvoker` | none: "tool calls are not available in this cox" | K7d, the session's tool path |
| `ModelCaller` | none: "model calls are not available in this cox" | K7d, the router and budget gate |
| `HttpTransport` | none: "http is not available in this cox" | K7d, a transport that does not follow redirects |
| `redraw` | none: the archive's answer for an import it never served | K7d, the UI adapter |
| `bindDesktopSink`, `bindTool`, `bindProvider` and `withProvider`, `takeNotices`, `SessionContext.fold` | | K7d |

A seam's failure is a `CoreFailure` with the session's `CoreError`; the plugin sees its text, or `Budget` for a
model call.

### A large tool result

`mise run bench:plugins` now also times a guest (`LargeResultModule`, its WAT in the KDoc) that calls
`cox_invoke_tool` for a tool whose visible text is 1,000,000 bytes and copies the whole reply out of the kernel
block as the PDK does: one `load_u64` call per 8 bytes, then the rest a byte at a time. On the same M3 Max,
`macosArm64` release, load average 15–30 (other builds were running), median / p95 over 20 runs:

| Part | ms |
|---|---:|
| The whole crossing: the invoke, the reply's JSON, the kernel block and the guest's copy | 30.449 / 33.778 |
| The host's half alone: the invoke, `ToolOutput` to JSON, key order, the reply's bytes | 5.497 / 7.013 |

So about 25 ms of 30 is the guest's copy: some 125,000 `load_u64` host calls at the measured 179 ns round trip.
The host's own work is small. The cheaper form for large payloads is therefore a bulk copy into guest memory
(one host call writing the block where the guest asks), not a different encoding. That needs no kwa change, but
it changes the guest SDKs' read loop, so it is left for when the SDKs are ported; the kernel's `load_u64` stays
what extism defines.

### Differences from the archive

- `cox_http` goes out through the session's `HttpTransport`, so cox has one HTTP stack. It can send what that
  client sends: a GET without a body and a POST. Every other method, and a GET with a body, is refused with
  `Failed`, not sent as something else.
- The 30 s limit is a limit on silence, as the transport counts it, not on the whole exchange.
- A repeated response header keeps its first value; the archive joined them with ", ".
- The URL sent drops a user name and password; the archive sent them. A host that is not plain ASCII, or that is
  percent-encoded, is refused, where the archive's URL parser converted it.
- `cox_redraw` was declared and never served. With no `redraw` sink it answers as the archive did. With one it
  needs a `ui.` line or `desktop.canvas` (the SDK's "any `ui` capability") and is refused in a render.
- A host function blocks the plugin's worker with `runBlocking`, where the archive blocked on the session runtime.
- "bad argument" messages carry kotlinx's text after the prefix, not serde's.
- The archive's `cox_http` had no private-address check (only the URL's host against the `net` grant), so there
  is none here either; the grant decides.

### Left for later slices

- K7g: the grants behind `GrantedLines` and the store behind `PluginKv`. The kv limits are written twice, in
  `PluginKv` and in the store, until K7x joins them (done: `PluginKv`'s are the store's `KV_VALUE_LIMIT` and
  `KV_PLUGIN_LIMIT`).
- K7d: the seams above, the event tap that feeds `SessionContext`, a session `HttpTransport` that does not follow
  redirects (the kit's Ktor client follows them for a GET today), and the deadlines.
- The archive's tests that run a tool through the real permission engine and archive come with K7d.

## The plugin lifecycle (K7g)

K7g ports what the archive's `cox-plugin` did around a plugin before and after it runs (`discover.rs`, `grant.rs`,
`install.rs`, `fs.rs`), the `cox plugin` commands (`plugin_cmd.rs`, `cli.rs`) and the doctor rows (`doctor.rs`), at
archive commit 1e4aa23.

### Ported

- Discovery (`discover`): user plugins under `<cox home>/plugins/<id>/`, read through `current` or a `link`, and
  project plugins under `<repo>/.cox/plugins/<id>/`. A package that does not load is listed as skipped with why;
  nothing in it runs to be listed. `loadManifest` is the one validation install, link, update and discovery share.
- The package digest (`packageDigestOf`): SHA-256 over each regular file's `/`-joined path, NUL, its length as 8
  bytes big-endian and its bytes, in UTF-8 byte order. `PackageDigestTest` is the drift check: it pins the digest a
  byte-for-byte Python port of the archive's `package_digest` gives a tree whose paths sort differently in UTF-8, in
  UTF-16 and per component, plus the empty package and the fixed link digest. A grant the archive wrote keys the
  same digest.
- Grants (`checkGrant`, `capabilityList`): a grant is keyed by plugin id, scope (user, or project with its root)
  and digest, and covers the capability lines it was approved for. A new digest, a widened capability or a
  disabled row is not granted; a linked plugin's grant keys the fixed link digest, so only widening re-asks. The
  rows live in the store (`migrations/3.sqm`, `Plugins.sq`, `SqliteStore.plugins()`), with the per-plugin kv and
  the archive's quotas (64 KiB a value, 1 MiB a plugin).
- `EffectiveGrants`, the seam K7x wires to K7h: `fun lines(manifest: PluginManifest): Set<String>`, the same shape
  as K7h's `GrantedLines`. `EffectiveGrants.ManifestOnly` grants what the manifest asks, as K7h's default does;
  `EffectiveGrants.granted(discovered, store, projectRoot)` reads the grants on file. The adapter is
  `GrantedLines { effective.lines(it) }`.
- WASI mounts (`computeMounts`): each granted `fs.read` and `fs.write` root, `$PROJECT`, `$HOME` or `$PLUGIN_DATA`
  based, passes `:sandbox`'s `confine`; a write root that is or holds `.git` or `.cox` is refused, since a mount
  cannot hide a subdirectory; a read root also granted for write is mounted once, writable. `$PLUGIN_DATA` is
  `<cox home>/plugin-data/<id>`, created on first mount. The loader takes the mounts as kwa preopens.
- The install layout (`stagePackage`, `activateVersion`, `linkPackage`, `removePlugin`): a version is staged
  through a synced `.tmp` sibling and digested again before the rename, `current` and `previous` are swapped
  atomically, and at most one previous version is kept. A removal never follows a link and refuses a directory that
  resolves outside its root.
- `PluginHost.stop` and `isStopped`, set by remove.
- `cox plugin` `list [--json]`, `install <dir>`, `link <dir>`, `enable <id> [--project]`, `disable <id>
  [--project]`, `update [<id>… | --all] [--check] [--rollback]` and `remove <id> [--keep-data]`, each with `--yes`
  where the archive had it, with the archive's text lines and JSON keys. Headless never approves an update: without
  a terminal and without `--yes` it warns and keeps `current`. Remove deletes the files, every grant row and the kv,
  and notes what config and `keybindings.toml` still name the plugin.
- `cox doctor`: one row per discovered plugin (loaded, disabled, not granted, or skipped with why; `dev` for a
  linked one), none when there are no plugins.

### Differences from the archive

- kwa gives every preopen full rights, so a read-only mount is a cox-side `WasiFileSystem` decorator
  (`ReadOnlyFileSystem`) that refuses every write with `EPERM`.
- `remove` without `--keep-data` also deletes `<cox home>/plugin-data/<id>`; the archive left it behind.
- On Windows every `cox plugin` command and the doctor say plugins are not available on this platform yet.
- There is no `cox plugin info`: the archive had none either, and `list --json` carries each plugin's details.
- `install` and `update` take local directories only; K7u adds the URL and git sources.
- The approval question prints after the capability lines it asks about, where the archive printed it before them.
- The wasm path check reuses `:plugin-api`'s package path rule, which is stricter than the archive's.
- Manifest errors are worded by the Kotlin TOML reader, not figment.
- A relative `install` or `link` path resolves against `--cwd`.
- `list` sanitizes the version and the skip reason, as it does every other manifest string.
- The config references `remove` notes are providers, tiers and MCP servers: the Kotlin config has no plugin table
  yet.
- A bare `--project` is given an empty value only under `cox stats`, so `cox plugin enable --project` stays a flag.

### Left for later slices

- `EffectiveGrants` into K7h's `GrantedLines`, the store's kv behind `PluginKv`, and loading discovered, granted
  plugins into a session with the mounts `computeMounts` gives: done in K7d (below).
- K7u: install and update from git or a URL (done, below).
- Windows once kwa builds there ([kwa#16](https://github.com/pyrlyn/kwa/issues/16)).

## Plugin distribution (K7u)

K7u ports the archive's P53 (`plugin_fetch.rs`, the fetch half of `plugin_cmd.rs`, `docs/design/plugins.md` §1) at archive
commit 1e4aa23: `cox plugin install` from an https archive or a git repository, and `update` re-reading what that
recorded. Every source ends in K7g's one install path: `loadManifest`, the package digest, `stagePackage`, then the
grant question. Nothing in a fetched tree runs before its grant.

### Ported

- Sources (`InstallSource`, `parseInstallSource`): a folder; `https://<url> --sha256 <hex>` for a `.tar.gz`; `git+<url>
  --rev <tag|commit> [--path <dir>]`. `--sha256` is required with a URL and must be 64 hex digits; `http://`, `file://`
  and every other scheme are refused before a byte is fetched. A git URL is https, ssh or file only, so a
  `<transport>::<address>` helper (`ext::` runs a command) has no `://` and is not a URL. `--rev` is plain text and
  never starts with `-`; `--path` is relative and has no `..`; the flags of one kind are refused on the others.
- Fetching (`fetchSource`, in `:plugin-host`): an archive is downloaded and refused unless its SHA-256 is the pinned
  one, before anything is unpacked. `tar -tf` and `tar -tvf` then list it: a name that is absolute or holds `..`, and
  any entry that is not a plain file or a directory (symlinks, hard links), refuse the whole archive before `tar` writes
  a byte; after extraction a walk refuses any link again. The package is the tree or its one top directory. Git is
  `git clone --depth 1 --no-recurse-submodules --branch <tag>`, or `init` and a depth-1 `fetch` of a full commit hash; a
  `--rev` that names a branch is refused (so `update` never follows a moving target), as is one that is neither a tag
  nor a whole hash. `.git` is removed before the digest, every step of `--path` must be a real directory in the clone,
  and the resolved commit is what is recorded.
- Staging (`Staging`): `<cox home>/plugins/.staging/<random>/`, removed on every exit; a leftover older than a day is
  swept by the next install. Discovery already skips dot-names.
- The seams. `CommandRunner` runs `git` and `tar` (the real one, `SystemCommands`, is the kit's bounded `process` run:
  no stdin, an output cap, a deadline that kills the tree; `git` runs with `GIT_TERMINAL_PROMPT=0`, `GIT_CEILING_DIRECTORIES`
  at `.staging`, `core.fsmonitor=false`, and the user's `GIT_DIR`, `GIT_WORK_TREE` and `GIT_INDEX_FILE` removed).
  `ArchiveDownloader` is the archive's bytes: the command line's is `TransportArchives` over `:provider`'s
  `KitTransport.withoutRedirects()`, which follows up to ten redirects itself, each only to https (K7x, as the
  archive's `https_redirects`), a test's is a map. `Devices.fetch` carries both, so no test reaches the
  network.
- The record (`recordOf`, `sourceFromRecord`): the grant's source is `{kind: "url", url, sha256}` or `{kind: "git", url,
  rev, commit, path}`, the archive's JSON. `update` reads it back through the same checks as a new install, so a row that
  no longer passes (an `http://` URL) is refused, not fetched.
- `update`: an archive is fetched at the same URL and hash, so changed bytes there are a hash mismatch with the hint to
  reinstall with the new hash, never a silent update; a git source is cloned at the same `--rev`, so a tag that moved
  gives a new digest, the capability diff and the grant question again, and the new commit is recorded. `--check` fetches
  and prints and changes nothing; headless without `--yes` keeps `current` and warns.
- On Windows the commands still say plugins are not available on this platform yet, before anything is read or fetched.

### Differences from the archive

- Extraction is still the system `tar`, as in the archive: no extraction library is added. BSD and GNU tar both read a
  `.tar.gz`. The tests build their archives byte by byte (a `..` name, an absolute name, a symlink and a hard link entry
  no `tar` would write) and with the real `tar -czf`.
- A download is capped at 64 MiB (`MAX_ARCHIVE_BYTES`), by its declared length and by what arrives; the archive had no
  cap. It is far past a manifest and a module and keeps a hostile server from filling memory before the hash is checked.
- `git` and `tar` run through the kit's bounded run (deadlines of 5 and 2 minutes, an 8 MiB output cap), not a bare
  `Command`; a missing program or a deadline is a refusal worded for the user.
- `git` removes `GIT_DIR`, `GIT_WORK_TREE` and `GIT_INDEX_FILE` from its environment, as `:tools`'s checkpoints do; the
  archive only set the ceiling.
- A decompression bomb is bounded only by the pinned hash: the archive did not limit what `tar` writes either.

### Left for later slices

- A size limit on what `tar` writes needs the kit's process runner to offer it.
- `cox plugin new` and publishing the plugin API and SDKs (P53's remaining cards) are not part of K7.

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
  instruction files, the skills index and the memory index join the instructions block of the system prompt after
  its first line, through `SessionSetup.stable`, the files in the archive's order and under
  `context.instruction_budget_tokens`; the deferred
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

- Firing hooks: done in K7d (below), except at compaction, which waits for that feature; in subagents since K8.
- `harness.rs` (the memory index rebuild for an outside harness): it serves memory, which is `:memory`'s, and has no
  caller until a harness surface exists.
- Running a file command. The archive never expanded one at runtime either; `Commands.expand` is ported and
  tested, and running it needs the `` !`cmd` `` includes to go through the session's sandbox. Until then the core
  answers a file command, as it answers `/skills`, with "not supported yet".
- Agent definitions are read and on `Opened.extensions`; the `agent` tool that uses them came in K8.
- Path rules need the core to report the files a request touches, and output styles need `/output-style`; both
  are ported with tests and not wired.
- Plugin skills and agents (`Skills.merge`, `Agents.merge`) join once the plugin host loads plugins (K7g).

## The adapters (K7d)

K7d ports the session's ends of the plugin host and fires the session's hooks: `hooks.rs`, `tool.rs` and `live.rs` of
the archive's `cox-plugin`, the plugin half of `cox-session`'s assembly (`plugins.rs`) and the trigger points of
`cox-core`'s `hooks.rs` and `turn.rs`, at archive commit 1e4aa23. It comes in two pull requests: this first one is
the hook seam, the user's hook commands, plugin hooks and tools and the loading; the second adds the provider, the
event tap, the advisor and the UI render.

### Ported

- The core's hook seam (`HookSite`, `SessionSetup.hook`). The session asks one `Hook` at each trigger point:
  `SessionStart` on the first turn (`source` is `startup` or `resume`, and its `additional_context` joins the volatile
  system block), `UserPromptSubmit` before the prompt joins the history (a block refuses the turn with "prompt blocked
  by hook: …", a rewrite replaces the text, and its context follows the prompt to the model), `PreToolUse` before the
  permission engine (a block is the result "blocked by hook: …", a rewrite is rated again), `PostToolUse` and
  `PostToolUseFailure` with `tool_response {text, is_error}`, `Stop` after a turn that ended by itself, and
  `SessionEnd` when the session ends. Every payload carries `session_id`, `cwd` and `hook_event_name`. A hook that
  fails is a warning "hook X skipped: …" while `hooks.fail_open` is on, and blocks otherwise.
- The user's hook commands. `openSession` builds `HookChain(ShellHooks(config.hooks, process), plugin hooks)`, where
  `SandboxedHookProcess` runs each line as `/bin/sh -c` under the session's own sandbox policy, the confinement
  `bash` gets, on pipes (`PipedRunner`, `KitPipedRunner`, which the status line now shares), with only the child
  allowlist of the environment.
- `PluginHooks`: a plugin's `cox_hook` export behind the protocol's `Hook`, hearing only its `hooks:<Event>` grant
  lines, with `HookCall.event` in the protocol's form and the outcome read as the protocol's `HookOutcome`. Every
  failure is `Failed("plugin <id>: …")`. The deadline is `hooks.timeout_s`, cut to the plugin's call budget.
- `WasmTool`: each granted tool a plugin declares in `cox_init` becomes `wasm__<id>__<tool>`, always deferred and
  exclusive, `write` unless the plugin says otherwise, its input schema `{"type":"object"}` by default, its subject
  the qualified name. A tool not granted, declared twice or not valid is dropped with the archive's warning. The
  specs are frozen for the session and sorted by plugin id, then tool. A call binds the plugin's `ToolSlot`, so
  `cox_output` lines stream to the call and `cox_cancelled` sees a cancel; one lock per plugin keeps a queued call
  from binding over a running one. A removed plugin's tool is denied "plugin removed"; a timeout is the tool timeout.
- `LivePlugins`: load under the grant, then `cox_init` once with the session's id, before the session is built, so
  the tools are in the first request. On a surface that cannot show them, keys, UI and desktop contributions are
  dropped with one notice; on the desktop, what is not granted. A plugin whose `cox_init` fails is dropped with a
  warning.
- The assembly (`PluginAssembly`, `PluginParts`): discovery, the grant check with the archive's warnings ("plugin X
  is disabled; run `cox plugin enable X`", "… needs approval; run …", "plugin X skipped: …", "plugin X failed to
  load: …"), `EffectiveGrants.granted` wrapped as `GrantedLines`, the store's kv behind `PluginKv` (`StoreKv`, which
  blocks on the plugin's worker), the WASI mounts, and `refuse_provider_hosts` (`providerHostInNet`): a plugin whose
  `net` covers a provider host is not loaded. macOS and Linux get `hostPlugins()`; Windows and the JVM have no
  `PluginParts`, so nothing loads there and `cox plugin` still says plugins are not available.
- `cox_http` goes out through `KitTransport.withoutRedirects()`, which hands a redirect back as the reply.

### Differences from the archive

- A `PreToolUse` hook's `additionalContext` alone replaced the tool's whole input in the archive; here it leaves the
  input alone.
- The context a `UserPromptSubmit` hook adds is kept on the user message (`UserMessage.context`), so a resumed session
  sends the model the same request; the archive held it for the one request only.
- The user's hook commands always run under the session's sandbox; on a host that cannot wrap a command line (no
  backend, or Landlock) the hook fails and the session fails open on it, as for the status line and stdio MCP servers.
- `hooks.enabled = false` turns off the user's hook commands only; granted plugin hooks still run.
- `prompt` hooks are not judged: the core has no side call to a model yet, so they continue.
- An `http` hook still fails open: there is no web client that blocks private addresses yet.
- A session's id is picked by the assembly before the session is built (`SessionSetup.id`), where the archive drew it
  before building as well but outside the session type.
- The kit's Ktor client always follows redirects, so `NoRedirectHttp` in `:provider` is cox's own client over the same
  Ktor 3.6.0 and the engine the kit links in. A kit option would remove it.
- No `[plugins.<id>]` config table existed in the first part, so `cox_init` got an empty table; the second part adds
  it.
- The grant verdict is read twice for a granted plugin (once for the lines, once for the warning); the archive read it
  once. It is one store row.

### Left for later slices

- The plugin provider, the event tap, the advisor and the late-bound `cox_invoke_tool` and `cox_model_call`: done in
  the second part (below).
- The UI render (status, panels, overlays, renderers, keys and commands) in the terminal with the 20 ms render
  deadline as gas, and the terminal surface name the TUI passes: the third part.
- Plugin `[[mcp]]` servers, `[[models]]`, `[[skills]]` and `[[agents]]`; external and cloud agents (K7e).
- Hooks at compaction, which wait for that feature.

## The provider, event tap and advisor (K7d, second part)

The second K7d pull request ports `provider.rs`, `events.rs`, `advisor.rs` and `plugin_model.rs` of the archive's
`cox-plugin`, the decision point of `cox-core`'s `advise.rs` and the provider and tap halves of `cox-session`'s
assembly, at `1e4aa23`.

### Ported

- `PluginProvider`: a `[[provider]]` row with `api = "plugin"` is a `Provider` whose call runs the guest's
  `cox_provider_stream` inside `HostEnv.withProvider`, so `cox_http` reaches the section's host and the host adds the
  key. Usage the guest leaves out becomes cox's estimate, and reported input under half of it is replaced and marked
  estimated. A trap whose text is a JSON `AbiError` keeps its kind: `transient` is `Overloaded`, which the session's
  retry backs off on; every other failure is a `BadRequest`. The deadline is the section's timeout plus 30 s. The
  session wraps it in `Retried` with the section's `max_retries` and in `Priced`, as every client.
- `PluginSections`: declarative `chat` and `responses` rows become compatible sections (a configured or built-in name
  wins, then the lower plugin id; `x-api-key` is skipped with a warning), and `api = "plugin"` rows become served
  sections, bound with `bindProvider`, named in `providers.abi`, a missing key a warning and a provider without
  auth. A section `tiers.code` names that a plugin serves is the session's provider.
- `PluginTap`: the session's `EventTap`. Every recorded event folds `SessionContext`; once the session is built it
  also goes, scrubbed, to each plugin that subscribed to its kind and holds `events:<kind>`, through a ring of 256
  that drops the oldest, one pump per plugin calling `cox_on_event` with the 50 ms event deadline. `Effects.notices`
  queue as `cox_notify` does, and after each event that is not a notice the queued notices are emitted from a
  coroutine of the session's own, since the tap runs inside the session's emit.
- `PluginAdvisor`: a plugin's `cox_decide` behind the protocol's `Advisor`, hearing only its `decide:<point>` lines.
  A call-out (`DecideOut.Call`) runs on the plugin's own section through the session's budget gate and ledger, then
  `cox_decide_resume`. A trap, timeout, bad output, refused call-out or answer that does not fit the question is
  silence; the first failure and the third, which turns the export off for the session, each leave one notice.
- The `route` decision point (`Advise`): before a user turn the advisor `[plugins.decide] route` names is asked within
  `route_ms`, with the static tier, the scrubbed prompt cut to 8000 characters and the offer (`cheap` only when a
  downgrade pays with the warm prefix, `Router.cheapPays`). Advice is followed only down, with `min_confidence`, and
  is kept as the turn's routed tier; every answer is recorded as `Event.Advised`. A `think` turn, `/think`, `--deep`
  and a pinned model are never asked.
- `cox_invoke_tool` and `cox_model_call` through the session (`PluginCalls`, bound late by `LateSeams`): a tool call
  takes the model's path (hooks, the permission engine, the sandbox, the archive) with any approval naming the
  plugin, after a notice saying whose call it is; a model call is routed as `Job.Plugin`, refused at `think`, gated
  by the budget and written to the ledger as turn 0.
- `[plugins]` in the config: `enabled`, `decide` and each `[plugins.<id>]` table, which `cox_init` now receives.

### Differences from the archive

- `:protocol` now depends on `:plugin-api`, as the archive's `cox-protocol` re-exported `cox-plugin-api`, so that
  `Event.Advised` and the `Advisor` seam carry its types.
- Only the `route` point is asked. `risk`, `approve_hint`, `compact`, `rank` and `salience` wait for the features they
  decide over (the permission probe, compaction, `tool_search` ranking and memory).
- The user's `[providers.<name>]` table overrides any section a plugin serves, field by field; the archive had this
  for `typesafe` alone.
- A plugin's `[[models]]` prices are not merged into the price table: the built-in one prices every call.
- The tap is part of `SessionSetup` and folds from the first event, but hands nothing to the plugins until the session
  is built, which is when the archive set it.
- A tap event is scrubbed string by string; the archive's rollout was scrubbed before the tap saw it.
- A plugin's `Effects.redraw` has nothing to mark yet: the UI render comes in the third part.

### Left for later slices

- The UI contributions (below).
- The decision points other than `route`; plugin `[[models]]` pricing; a clearer message for `tiers.code =
  "typesafe"` without the plugin, which still says the section is not built. K7j brought the `risk` point, the pricing
  and the message (below).

## The surface name and the widget renderer (K7d, third part)

### Ported

- The terminal UI and `--plain` open their sessions as the `tui` surface (`SessionSpec.TUI`), so a plugin's
  contributions are checked against the terminal, as the archive's TUI did. They opened as `headless` before, which
  dropped every UI contribution a plugin declared for the terminal. Found by a failing test first:
  `SurfaceNameTest` links the `surfaces` fixture and reads the drop notice.
- `PluginWidgets` (`plugin_ui.rs`): a widget tree drawn into a tessera buffer. Text, list, table, key-value, gauge,
  stack, image (its `alt` as one dim line) and block. Style tokens are the theme's colours, every string goes through
  `sanitizeWith`, newlines and tabs become spaces, a tree over the PL§8 caps draws `plugin output too large`, and a
  span's link is a `Link.To` the frame confines to `https://` and workspace paths before OSC 8.
- The ledger: five `plugin_ui` snapshots are drawn exactly by `PluginWidgetsTest` (every widget kind in the three
  themes, the image alt, the linked span without OSC 8).

### Differences from the archive

- The archive wrote the OSC 8 escape into a link's first cell, so `linked_span_with_osc8` shows it there with that cell
  underlined. tessera writes OSC 8 around the run when it flushes. `PluginWidgetsTest` checks the run and its target
  instead. Ivan decided on 2026-12-05 that this counts as corrected (`OSC8_AT_FLUSH`).

### Left for later slices

- The UI contributions: status segments, the panel and the overlay, leader keys, plugin slash commands, item renderers
  and `Effects.redraw`, with the render deadline (20 ms) as gas. They need the TUI's `Msg.Plugin`/`Cmd.Plugin` loop
  and a session service that calls `cox_render`, `cox_command`, `cox_key` and `cox_render_item`. Six ledger snapshots
  wait on it: two status segments, the panel and the overlay, and two item renders.
- The `/plugin` modals (new, widened and project grants, remove) and the `/plugin new` language picker: five snapshots
  that come with plugin management in the TUI.

Both came in the fourth part, below.

## The UI contributions in the terminal and plugin management (K7d, fourth part)

### Ported

- The session's side (`cox-session/src/plugin_ui.rs`): `PluginUi` in `:plugin-host` declares what each started plugin
  may show (slots by their grant lines, commands under `ui.commands`, keys under `terminal.keys`, render targets under
  `ui.render:<target>` or one of the plugin's own granted tools) and calls `cox_render`, `cox_command`, `cox_key` and
  `cox_render_item` on the control lane. A render's 20 ms deadline is gas; a timeout, a trap, a missing export or a
  stopped plugin answers `null`, a miss. `Opened.pluginUi`, `pluginRedraws` and `grantAsks` hand the surface what it
  needs.
- `Effects.redraw` and `cox_redraw` go to one `Redraws` sink per session, bound by the terminal while it draws.
- The TUI's loop (`cox-tui` `state` and `item_render.rs`): `Msg.Plugin` declares, renders, misses and answers;
  `Cmd.Plugin` asks. A miss keeps the last good render; three stop the slot, which then reads `⚠ <id> slow`. An
  overlay waits behind ` <id> …`. A status segment is a 24-column widget with priority -1, so it drops before any
  built-in segment. The panel takes up to 8 rows above the composer. `/<id>:<name>` runs a plugin command (a built-in
  of the same name wins); the leader `Ctrl+K` sends the next key to the plugins and nowhere else. An item renderer
  replaces a finished tool card's body or an assistant reply; the cell stays in view until the answer or 5 ticks,
  after which it keeps its own look.
- The runtime (`cox/src/session.rs`): `TuiPlugins` serves the requests one at a time off the loop's thread, the ones
  that piled up behind a slow render once each; `/plugin remove` stops the plugin, and the stop answers with a
  redraw.
- Plugin management in the TUI: the grant dialog for a new, widened and project plugin (the yes writes the whole
  requested list at the shown digest through K7g's `writeGrant`; the plugin loads next session), the remove
  confirmation, and `/plugin update` (pre-approved), `/plugin list` and `/plugin new` through the code `cox plugin`
  runs, its output as one notice.
- `/plugin new` (`cox/src/plugin_new.rs`): `scaffold` maps a name, a language (rust, go, kotlin, dart) and a `--with`
  list to the package files from the archive's templates, vendored into `data/plugin-templates` by
  `scripts/archive_fixtures.py` and embedded in `:plugin-host`; `writeScaffold` refuses an existing folder. The
  picker asks for the language when `--lang` is missing.
- The ledger: the 11 remaining K7 snapshots, 10 drawn exactly by `PluginScreensTest` and `PluginModalScreensTest`
  and one corrected (`BYTES_NOT_CELLS`, the narrow status row). The `/plugin new` picker snapshot was vendored again
  from `1e4aa23`, which lists Kotlin.

### Differences from the archive

- A plugin declared again replaces its commands; the archive only added new ones.
- A plugin's tool-card body is drawn through the widget renderer and read back as lines, so a link in it loses
  OSC 8 there (a plugin's own cell keeps it).
- `cox_redraw` reaches a sink only on the terminal surface; elsewhere nothing draws a plugin slot yet.
- `/plugin new`'s errors are worded without the archive's paths to its own design and research files.
- `cox plugin new` on the command line is not here yet: only `/plugin new` reaches the scaffold.

### Left for later slices

- `cox plugin new` as a command, over the same `scaffold` and `writeScaffold`.
- End to end, the `surfaces` fixture covers the status segment, `/glance:glance` and the leader key. No fixture
  declares a panel, an overlay or an item renderer, so those are held to `PluginUiTest` and `PluginScreensTest` in
  `:tui` only. The end-to-end tests are `TuiPluginsRunTest` in `:cli`.

## Jev, the first real plugin again (K7j)

Jev runs in cox as it did in the archive at `1e4aa23`: the committed `fixtures/plugins/jev` package installs from the
command line, is granted, serves the `typesafe` section and answers the `risk` and `route` points through a call-out
on that section. The fixture was not rebuilt: its `plugin.toml` matches the archive's, and `plugin_fixtures.py` pins
the same commit.

### Ported

- The `risk` decision point (`advise.rs` and the `risk` part of `monotone.rs`): `Advise.risk` asks once per tool
  batch, after every `PreToolUse` hook and before the engine judges any call. A call is an item only when raising it to
  destructive would turn the engine's allow into an ask or a denial, so a read-only call, a call already asked, or
  `bypass` never waits on a plugin. The question's state is the task (the last request, redacted), `cwd`,
  `workspace_roots` and `sandbox`; each item is the tool, subject, input and classifier risk, never a tool's output.
  Advice only raises: a confident severity score rounds onto read-only (0) to destructive (3) and the higher risk
  wins. The core holds `risk_ms` itself; a late or timed-out answer leaves the classifier's risk with the notice
  `plugin <id> gave no risk advice within <ms> ms; the classifier's risk stands`. An applied note is kept, sanitized
  and cut to 200 characters; an unapplied one is dropped. Unit tests: `RiskAdviceTest` in `:core`.
- The message for a section a plugin used to serve: `tiers.code = "typesafe"` without the jev plugin fails with
  ``provider `typesafe` is provided by plugin jev, not loaded; build `plugins/jev` and run `cox plugin install
  <dir>` `` (`SessionError.PluginNotLoaded`). A `cheap`, `code` or `think` tier naming `typesafe` when no plugin serves
  it opens on the default tier instead, with the notice `Jev moved to a plugin: …` (`MovedSections`).
- Plugin `[[models]]` prices: a section a plugin serves is priced by the catalog with the plugins' rows layered in
  (`LivePlugins.modelRows`), so a Jev call costs $0.042 per million input tokens and counts against the session's
  budget.
- End to end, offline (`plugins_jev.rs`): `JevRiskRunTest`, `JevFailureRunTest` and `JevRouteRunTest` in `:cli` install
  the fixture into a scratch home, point `[providers.typesafe] base_url` at the kit's loopback server and run a
  scripted session. They check the bearer the host adds (the key is never in the body or the rollout), the body
  (`jev-1.13.0`, the items, `<i>.severity` as a score), the usage row (`Plugin("jev")`, `Plugin("typesafe")`,
  `jev-1.13.0`, $0.042), the budget stop after one over-budget call, a 401 (one notice, no retry, fail open), a 529
  (three requests), three failures in a row turning `cox_decide` off, the `[providers.typesafe]` key, timeout and
  retries overriding the plugin's, a high answer that asks and is denied headless, a low answer that leaves the call
  alone, a late answer's notice, one request per tool batch, `route` moving a turn to `cheap` at 0.9 and not at 0.7,
  `think` ignored, and `cox plugin list --json` naming the provider and both models.

### Differences from the archive

- The high-risk case raises a scripted `write` in `auto` mode under `--approve on-failure`; the archive raised a
  `git push` under the sandbox. Both check the same thing: an allowed call becomes an ask, and headless denies it.
- A Jev run in the tests runs on the wall clock (`Scratch.cox(realTime = true)`): the plugin answers on its own worker
  thread, which the test dispatcher's virtual time would overtake at once.
- The archive's notice that `[providers.typesafe]` is ignored without the plugin is not ported: the Kotlin default
  config always carries that table.
- The catalog's warnings about a plugin row that would change a built-in one are not shown in the session. The
  built-in rows (`data/models`) and `data/config/default.toml` were vendored from an archive checkout other than
  `1e4aa23` and still carry `jev-latest` and the `typesafe` table, which the archive dropped when Jev became a plugin
  (T33.40.15), so every Jev session would warn. `models_data.py --archive` over `1e4aa23` drops the rows, and also
  moves two DeepSeek prices; that is left for Ivan to decide.

### Left for later slices

- `cox doctor` has no rows for a section a plugin serves, the catalog's plugin prices, or a plugin's models.
- `approve_hint`, `compact`, `rank` and `salience` are still not asked.
- The `route` point's `cheap` offer still reads the built-in prices, so a model only a plugin prices is never offered
  as `cheap`.
- The install pointer names `plugins/jev`, the archive's source folder; this repository has only the built fixture.
- The built-in `typesafe` section and its `default.toml` table stay, so the user's overrides keep working.

Both came in the fourth part, below.

## The UI contributions in the terminal and plugin management (K7d, fourth part)

### Ported

- The session's side (`cox-session/src/plugin_ui.rs`): `PluginUi` in `:plugin-host` declares what each started plugin
  may show (slots by their grant lines, commands under `ui.commands`, keys under `terminal.keys`, render targets under
  `ui.render:<target>` or one of the plugin's own granted tools) and calls `cox_render`, `cox_command`, `cox_key` and
  `cox_render_item` on the control lane. A render's 20 ms deadline is gas; a timeout, a trap, a missing export or a
  stopped plugin answers `null`, a miss. `Opened.pluginUi`, `pluginRedraws` and `grantAsks` hand the surface what it
  needs.
- `Effects.redraw` and `cox_redraw` go to one `Redraws` sink per session, bound by the terminal while it draws.
- The TUI's loop (`cox-tui` `state` and `item_render.rs`): `Msg.Plugin` declares, renders, misses and answers;
  `Cmd.Plugin` asks. A miss keeps the last good render; three stop the slot, which then reads `⚠ <id> slow`. An
  overlay waits behind ` <id> …`. A status segment is a 24-column widget with priority -1, so it drops before any
  built-in segment. The panel takes up to 8 rows above the composer. `/<id>:<name>` runs a plugin command (a built-in
  of the same name wins); the leader `Ctrl+K` sends the next key to the plugins and nowhere else. An item renderer
  replaces a finished tool card's body or an assistant reply; the cell stays in view until the answer or 5 ticks,
  after which it keeps its own look.
- The runtime (`cox/src/session.rs`): `TuiPlugins` serves the requests one at a time off the loop's thread, the ones
  that piled up behind a slow render once each; `/plugin remove` stops the plugin, and the stop answers with a
  redraw.
- Plugin management in the TUI: the grant dialog for a new, widened and project plugin (the yes writes the whole
  requested list at the shown digest through K7g's `writeGrant`; the plugin loads next session), the remove
  confirmation, and `/plugin update` (pre-approved), `/plugin list` and `/plugin new` through the code `cox plugin`
  runs, its output as one notice.
- `/plugin new` (`cox/src/plugin_new.rs`): `scaffold` maps a name, a language (rust, go, kotlin, dart) and a `--with`
  list to the package files from the archive's templates, vendored into `data/plugin-templates` by
  `scripts/archive_fixtures.py` and embedded in `:plugin-host`; `writeScaffold` refuses an existing folder. The
  picker asks for the language when `--lang` is missing.
- The ledger: the 11 remaining K7 snapshots, 10 drawn exactly by `PluginScreensTest` and `PluginModalScreensTest`
  and one corrected (`BYTES_NOT_CELLS`, the narrow status row). The `/plugin new` picker snapshot was vendored again
  from `1e4aa23`, which lists Kotlin.

### Differences from the archive

- A plugin declared again replaces its commands; the archive only added new ones.
- A plugin's tool-card body is drawn through the widget renderer and read back as lines, so a link in it loses
  OSC 8 there (a plugin's own cell keeps it).
- `cox_redraw` reaches a sink only on the terminal surface; elsewhere nothing draws a plugin slot yet.
- `/plugin new`'s errors are worded without the archive's paths to its own design and research files.
- `cox plugin new` on the command line is not here yet: only `/plugin new` reaches the scaffold.

### Left for later slices

- `cox plugin new` as a command, over the same `scaffold` and `writeScaffold`.
- End to end, the `surfaces` fixture covers the status segment, `/glance:glance` and the leader key. No fixture
  declares a panel, an overlay or an item renderer, so those are held to `PluginUiTest` and `PluginScreensTest` in
  `:tui` only. The end-to-end tests are `TuiPluginsRunTest` in `:cli`.
- `linked_span_with_osc8` stays deferred for Ivan's decision.

## Jev, the first real plugin again (K7j)

Jev runs in cox as it did in the archive at `1e4aa23`: the committed `fixtures/plugins/jev` package installs from the
command line, is granted, serves the `typesafe` section and answers the `risk` and `route` points through a call-out
on that section. The fixture was not rebuilt: its `plugin.toml` matches the archive's, and `plugin_fixtures.py` pins
the same commit.

### Ported

- The `risk` decision point (`advise.rs` and the `risk` part of `monotone.rs`): `Advise.risk` asks once per tool
  batch, after every `PreToolUse` hook and before the engine judges any call. A call is an item only when raising it to
  destructive would turn the engine's allow into an ask or a denial, so a read-only call, a call already asked, or
  `bypass` never waits on a plugin. The question's state is the task (the last request, redacted), `cwd`,
  `workspace_roots` and `sandbox`; each item is the tool, subject, input and classifier risk, never a tool's output.
  Advice only raises: a confident severity score rounds onto read-only (0) to destructive (3) and the higher risk
  wins. The core holds `risk_ms` itself; a late or timed-out answer leaves the classifier's risk with the notice
  `plugin <id> gave no risk advice within <ms> ms; the classifier's risk stands`. An applied note is kept, sanitized
  and cut to 200 characters; an unapplied one is dropped. Unit tests: `RiskAdviceTest` in `:core`.
- The message for a section a plugin used to serve: `tiers.code = "typesafe"` without the jev plugin fails with
  ``provider `typesafe` is provided by plugin jev, not loaded; build `plugins/jev` and run `cox plugin install
  <dir>` `` (`SessionError.PluginNotLoaded`). A `cheap`, `code` or `think` tier naming `typesafe` when no plugin serves
  it opens on the default tier instead, with the notice `Jev moved to a plugin: …` (`MovedSections`).
- Plugin `[[models]]` prices: a section a plugin serves is priced by the catalog with the plugins' rows layered in
  (`LivePlugins.modelRows`), so a Jev call costs $0.042 per million input tokens and counts against the session's
  budget.
- End to end, offline (`plugins_jev.rs`): `JevRiskRunTest`, `JevFailureRunTest` and `JevRouteRunTest` in `:cli` install
  the fixture into a scratch home, point `[providers.typesafe] base_url` at the kit's loopback server and run a
  scripted session. They check the bearer the host adds (the key is never in the body or the rollout), the body
  (`jev-1.13.0`, the items, `<i>.severity` as a score), the usage row (`Plugin("jev")`, `Plugin("typesafe")`,
  `jev-1.13.0`, $0.042), the budget stop after one over-budget call, a 401 (one notice, no retry, fail open), a 529
  (three requests), three failures in a row turning `cox_decide` off, the `[providers.typesafe]` key, timeout and
  retries overriding the plugin's, a high answer that asks and is denied headless, a low answer that leaves the call
  alone, a late answer's notice, one request per tool batch, `route` moving a turn to `cheap` at 0.9 and not at 0.7,
  `think` ignored, and `cox plugin list --json` naming the provider and both models.

### Differences from the archive

- The high-risk case raises a scripted `write` in `auto` mode under `--approve on-failure`; the archive raised a
  `git push` under the sandbox. Both check the same thing: an allowed call becomes an ask, and headless denies it.
- A Jev run in the tests runs on the wall clock (`Scratch.cox(realTime = true)`): the plugin answers on its own worker
  thread, which the test dispatcher's virtual time would overtake at once.
- The archive's notice that `[providers.typesafe]` is ignored without the plugin is not ported: the Kotlin default
  config always carries that table.
- The catalog's warnings about a plugin row that would change a built-in one are not shown in the session. The
  built-in rows (`data/models`) and `data/config/default.toml` were vendored from an archive checkout other than
  `1e4aa23` and still carry `jev-latest` and the `typesafe` table, which the archive dropped when Jev became a plugin
  (T33.40.15), so every Jev session would warn. `models_data.py --archive` over `1e4aa23` drops the rows, and also
  moves two DeepSeek prices; that is left for Ivan to decide.

### Left for later slices

- `cox doctor` has no rows for a section a plugin serves, the catalog's plugin prices, or a plugin's models.
- `approve_hint`, `compact`, `rank` and `salience` are still not asked.
- The `route` point's `cheap` offer still reads the built-in prices, so a model only a plugin prices is never offered
  as `cheap`.
- The install pointer names `plugins/jev`, the archive's source folder; this repository has only the built fixture.
- The built-in `typesafe` section and its `default.toml` table stay, so the user's overrides keep working.

## External agents from plugins (K7e)

The first K7e pull request ports P35 at `1e4aa23`: `external_agent.rs` of `cox-plugin` (the command, the package
program, the `PATH` check), the stream-json mapper of `cox-core`, the drivers of `cox-session`'s
`external_agents.rs` and the per-turn ACP driver it built on `cox-acp`'s client.

### Ported

- `ExternalAgentCommand` in `:plugin-host`: a granted plugin's `[[external_agents]]` entry resolved once, when the
  plugin loads. A `command` with a `/` must be a regular, executable file inside the package (no link, no `..`); a
  bare name is looked up on `PATH` for each session. The argv is wrapped once by the session's sandbox with network
  on, so a plugin-shipped program never runs bare: a host with no backend, and Landlock, which confines in a hook an
  argv cannot carry, skip the entry with a warning naming the plugin. Danger-full-access, the user's own choice, runs
  it as it is.
- `ExternalAgent` in `:protocol`, the driver seam: `turn` streams events into the caller's turn and returns usage, and
  a failure is `CoreError.ExternalAgent`, which is never retried as a provider error is. `SessionSetup.externalAgents`
  and `Session.externalAgents` hold the drivers.
- `externalDrivers` in `:session`: one driver per entry whose CLI is on `PATH` and whose key is set, through
  `Credentials.find(key_env, name)` as a provider key is; one warning for each entry left out. The child gets the
  `CHILD_ENV_ALLOWLIST` of cox's environment and the entry's key only, so cox's own provider keys stay behind.
- `StreamJsonMapper` in `:core` and the stream-json driver: the CLI runs once per turn with the prompt as its last
  argument, each line becomes events (the init line a notice, assistant text an item, each tool call an item with
  its sanitized output, the result line the turn's end), and an unrecognised line is a warning cut to 200 code
  points. A run that ends without its `result` line is the agent's error with its stderr tail.
- The ACP driver (`AcpAgentDrivers` in `:acp`, handed to the session as `StandIns.acpAgents` by `cox run`, `cox acp`
  and the terminal UI): `initialize`, `session/new` and one `session/prompt` per turn, the agent's message chunks
  becoming the turn's answer. A `session/request_permission` is judged by the session's own permission engine; only
  an allow selects `allow_once`.
- However a turn ends, cancelled included, the agent's process is closed, which kills its process group.
  `pipedChild` takes a working directory and `ChildPipe` keeps a 2 KiB stderr tail for these errors; `PipeLines`, the
  line reader `LineTransport` used inside, is shared with the stream-json driver.

### Differences from the archive

- Nothing dispatches to a driver yet. The archive ran an external agent as an `agent(preset: "<name>")` subagent or
  background task; cox has neither until K8, so the drivers are assembled, checked and installed on the session, and
  K8's dispatch calls `turn` or `taskTurn`.
- The ACP client offers no file system methods and no terminal: the agent works with its own tools inside its
  sandboxed process. The archive's client served `fs/*` and `terminal/*` from cox's tools.
- A permission the engine would ask about is refused: a turn of an external agent has no route to the user yet.
- `:acp` depends on `:session`, where `AgentLaunch` starts every agent one way, so the client is injected as a stand-in
  rather than `:session` naming `:acp`.
- An `acp` entry on a surface with no ACP client is left out with a warning; every cox surface passes one today.

### Left for later slices

- Dispatch through `agent(preset: …)`, background tasks and the approval of a task's turns (K8).
- `[external_agents.<name>]` entries in the config (archive T52.2), the `cox doctor` row for each external agent
  (T35.8) and external agents as run targets (T68.7).
- The full ACP client with `fs/*` and `terminal/*`, and the top-level ACP agent session of the desktop clients (K10).
- Cursor Cloud Agents and `:cloud-agents`: the second K7e pull request, below.

## Cursor Cloud Agents (K7e, second part)

The second K7e pull request ports P56 at `1e4aa23`: the `cox-cursor-cloud` crate (the wire types and the client),
migration 7's `cloud_runs` table of `cox-store`, and the cloud driver of `cox-session`'s `external_agents.rs` that
a plugin's `[[cloud_agents]]` entry becomes.

### Ported

- `:cloud-agents` on every target and `jvm`: the Cloud Agents v1 wire (`CreateAgentRequest`, `Run`, `RunStatus`,
  `UsageResponse`, the SSE `StreamEvent`s, unknown events and fields kept as they come) and `CloudClient` over
  `:provider`'s `HttpTransport`. The key goes out only as a sensitive bearer header, `Credentials.bearer` refuses one
  that cannot be a header, every error text has the key replaced by `[redacted]`, and `toString` leaves it out. Only
  a GET is retried, by the provider's `RetryPolicy`; a create or a cancel is sent once, as the archive did. An id that
  would change the path (`/`, `?`, `#`, `.`, `..`, spaces) is refused before any request. The run stream resumes
  after its last event id with a fresh read of the run between tries, skips the status a resume sends again, ends at
  `410 Gone` and at a terminal run, and gives up after the policy's retries.
- The `cloud_runs` table (`migrations/4.sqm`) and `CloudRunStore` in `:store`: a run is inserted once, its status
  follows the stream, `unsettled` lists a session's runs still owing a status or their usage, and
  `markUsageRecorded` is won once, so a run's tokens are counted once.
- `cloudDrivers` and `CloudDriver` in `:session`: one driver per granted entry whose key resolves through
  `Credentials.find(key_env, backend)`, a warning for each entry left out, installed on `Session.externalAgents` with
  the plugin's external agents. A driver is `backgroundOnly` and its ledger model is the entry's model or
  `cursor:auto`. A task's turn reads `origin`, refuses any host but GitHub and sends `https://github.com/<owner>/<repo>`
  rebuilt from the owner and repository alone, so a credential, port or path in the remote never leaves. The
  permission engine decides `CloudAgent(<owner>/<repo>)` before any request; the starting ref is the current branch,
  and a `HEAD` that is not on `origin` is a warning in the approval text and at the top of the answer. The run is
  recorded before it is followed (a run that cannot be recorded is cancelled), the streamed assistant text is the
  answer (thinking and tool events are not), a cancelled turn cancels the run and records it `CANCELLED`, and the
  usage of an ended run is claimed once and returned as the turn's usage at `$0`, as Cursor reports no price.
- `gitOutput` moved from `:cli`'s terminal inputs to `:tools`, so the terminal UI and the cloud driver's `HostGit`
  read git one way.
- The recorded fixtures of the client tests and of the archive's end-to-end run, imported by
  `scripts/archive_fixtures.py` into `fixtures/cloud-agents` and `fixtures/cloud-agents-run`; the session tests also
  load the `cursor-cloud` plugin fixture.

### Differences from the archive

- The API host is fixed: the archive's loopback base URL for its tests is not ported, as every test injects the
  transport.
- A cancel sends an empty JSON object as its body: `HttpCall` sends a GET when there is no body.
- An ask is refused with the approval text and the rule that would allow it: a background task has no route to the
  approval prompt until K8.
- Nothing dispatches to the driver yet, and nothing writes its usage to the ledger: K8's background tasks call
  `taskTurn` and record what it returns.

### Left for later slices

- Resuming a session's unsettled runs when it opens and finalizing them (archive `resume_runs`): it needs K8's task
  records.
- Dispatch as a background task, the approval prompt for a task's turn and the ledger row (K8).
- Follow-up prompts to a running agent (`createRun`, which the client has) and `autoCreatePR`.

## Modules

| Module | Archive | Targets |
|---|---|---|
| `:ext` | `cox-ext`, without presence (K6s) and memory (K4) | every target and `jvm` |
| `:plugin-api` | `cox-plugin-api` | every target and `jvm` |
| `:plugin-host` | `cox-plugin` | macOS and Linux, where kwa builds |
| `:cloud-agents` | `cox-cursor-cloud`; its table is in `:store`, its driver in `:session` | every target and `jvm` |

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

## The Kerf IDE contract (K7f)

The archive's P70 was code, not a plan: Kerf T4.1 (`[capabilities.ide]`), T4.2 (`[[language_servers]]` and
`[[debug_adapters]]`) and T380 (levels for `buffer` and `git`, routable entries) all landed in `cox-plugin-api` at
`1e4aa23`, with the design in `docs/design/plugins.md` §7e and §16. K7i ported that code with the rest of the
manifest, together with its tests and the schema drift checks, so this slice adds no production code. It pins the
part an IDE host reads and records what it may rely on.

### Ported

The contract, as `:plugin-api` holds it:

- `[capabilities.ide]` is `IdeCaps`: `lsp`, `dap`, `index` and `terminal` are flags; `buffer` is `"read"` or `"edit"`
  and `git` is `"read"` or `"write"`. An absent table is every class off. `true` or any other word for a level is a
  parse error, never a guess at a level. A package without `wasm` may not request any of them.
- Grant lines (`IdeCaps.grantLines()`): `ide.buffer.read`, `ide.buffer.edit`, `ide.lsp`, `ide.dap`, `ide.index`,
  `ide.terminal`, `ide.git.read`, `ide.git.write`. A higher level lists its lower line too, so widening adds one line
  and the digest-bound grant asks again. `ide.terminal` never covers `terminal.keys`.
- The process tables: `LanguageServerDecl` (`name`, `languages`, `globs`, `command`, `args`, `env`, `config`) and
  `DebugAdapterDecl` (the same without `globs`). Validation: a non-empty `command`, `env` keys that are variable
  names, unique names that still fit once joined to the id, a server with `languages` or `globs` and an adapter with
  `languages` (T380). The plugin declares the process and the host spawns it.
- Grant lines for the tables (`lsp:<name> <command and args>`, `dap:<name> ...`) are written by `:plugin-host`'s
  `capabilityList` (K7g), as `grant.rs` wrote them in the archive.

`IdeContractTest` is the new part. It reads the vendored `plugin.schema.json` and checks: the schema names exactly
the six classes and the levels `read`/`edit` and `read`/`write`; the grant lines the schema implies are exactly the
lines the maximal request emits; widening a level adds exactly one line; the process tables require `name` and
`command` and have the archive's fields; and the routing and duplicate errors read as the archive's did. Renaming a
line in `grantLines()` was checked to fail it.

### Differences from the archive

- The archive's `capability_list` sorted all grant lines; `IdeCaps.grantLines()` returns them in declaration order
  and the sort belongs to the list the host builds (K7g), as before.
- The archive's PL§16 prose (what each class allows and does not) is not copied: cox has no `plugins.md` yet. The
  list above is its content in short; the rule that matters to a host is that every class is a gate on a host
  function, never a way for a guest to start a process.

### Left for later slices

- Enforcement. Nothing yet decides whether a call is within an `ide.*` class: K7g owns the grant on file and the
  check that a manifest's lines are covered, and K7h and K7d own the host functions and adapters that must test the
  granted line (`ide.buffer.edit`, not `ide.buffer.read`) before they act. The archive had no host function for any
  IDE class either, so there is no contract for their payloads; the first IDE host defines them.
- A download or install hint for language-server binaries stays open, as in the archive.
- Kerf's own table names may still change; the manifest denies unknown keys, so a rename is a manifest break and a
  schema change that the drift tests will show.
