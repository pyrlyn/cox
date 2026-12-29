> [!WARNING]
> **In development.** This project has no stable release yet.

<h1><picture><source media="(prefers-color-scheme: dark)" srcset="assets/logo-dark.svg"><img src="assets/logo.svg" width="32" height="32" align="absmiddle" alt=""></picture> cox</h1>

A modular terminal coding agent with a safe, event-driven core, rewritten from scratch in
**Kotlin Multiplatform** with **Kotlin/Native** as the runtime.

cox is named for the coxswain: it steers the work while models, tools and extensions row. It is one reliable,
testable agent core with several ways to use it: an interactive terminal UI, headless automation (`cox run -p`),
editor integration through ACP, MCP tools for other agents, an app server and native desktop clients.

> [!NOTE]
> Status: K4 Storage, archive, memory. The session loop (K1), the provider wires (K2), the tools with the
> permission engine and the sandbox (K3), the SQLite store with checkpoints, rewind and memory (K4) are libraries
> with their tests. Nothing assembles them into a session yet (K5); the `cox` binary answers `--version` and
> `cox stats`. The previous implementation, in Rust, is
> archived at [pyrlyn-archive/cox](https://github.com/pyrlyn-archive/cox) and is the behavioural reference.

## Why a rewrite

The Rust implementation grew to 37 crates and a SwiftUI desktop app, but it never shipped a signed release, never
ran on Windows, and kept separate UI logic per surface. The rewrite keeps its design decisions and its tests as the
parity bar, and adds what it lacked: one code base for macOS, Linux and Windows, and a native UI layer that agents
can read and control. See [docs/archive-analysis.md](docs/archive-analysis.md).

## Design principles

- **One event stream.** `Submission` values enter a pure core state machine and typed `Event` values leave it.
  Every surface consumes the same events.
- **Safe by default.** Permission decisions are centralized, model paths stay inside the workspace, and shell
  commands run in a sandbox unless the user deliberately chooses otherwise.
- **Lossless context.** Full tool output is archived before it is shortened for the model, and stays retrievable.
- **Visible costs.** Provider usage is recorded per request; routing between cheap, code and think tiers is explicit.
- **Agent-readable UI.** Screens are described in [Weft](https://github.com/pyrlyn-archive/weft), an open UI format
  that an agent can read, validate, patch and drive, rendered natively on each OS.

## Stack

| Layer | Choice |
|---|---|
| Language | Kotlin, Kotlin Multiplatform |
| Runtime | Kotlin/Native executables and libraries; JVM only for fast tests and tooling, never shipped |
| Targets | `macosArm64`, `linuxX64`, `mingwX64` (plus `jvm` for tests) |
| Build | Gradle (Kotlin DSL) with the wrapper pinned |
| Tools | mise for every tool version; Python (uv) for scripts and evals |
| CI | Generated from CUE (`ci/cue`, `mise run ci:gen`), with a drift check |
| Quality | detekt, ktlint, no magic numbers, a test for every bug, no network in tests |
| Terminal UI | [pyrlyn/tessera](https://github.com/pyrlyn/tessera) is required; cox `:tui` is built on it |
| WebAssembly plugins | [pyrlyn/kwa](https://github.com/pyrlyn/kwa) is required; do not adopt another WASM engine |
| Native interop | cinterop for SQLite, tree-sitter, sandbox and terminal APIs; a Kotlin/Native framework and C ABI for desktop clients |

No library is added without approval, except [pyrlyn/tessera](https://github.com/pyrlyn/tessera) for the Terminal UI and [pyrlyn/kwa](https://github.com/pyrlyn/kwa) for WebAssembly plugins, which are required; the plan lists the other candidates.

## Build

Tools are pinned in `mise.toml`; run `mise install` once.

```bash
mise run check                                             # everything CI runs
mise exec -- ./gradlew check                               # compile and link every target, tests, lint
modules/cli/build/bin/macosArm64/debugExecutable/cox.kexe --version
```

How the build, the toolchain and CI fit together is in [docs/design/k0-foundation.md](docs/design/k0-foundation.md);
the session loop is in [docs/design/k1-core-loop.md](docs/design/k1-core-loop.md); the provider wires and the
model catalog are in [docs/design/k2-providers.md](docs/design/k2-providers.md); permissions, path confinement and the tools are in [docs/design/k3-tools.md](docs/design/k3-tools.md); module boundaries are in [docs/design/modules.md](docs/design/modules.md). Agents start with [AGENTS.md](AGENTS.md).

The documentation is an Obsidian vault; its map is [docs/Home.md](docs/Home.md).

## Plan

The full plan is in [docs/plan.md](docs/plan.md):

1. Goals and non-goals
2. Decisions carried over from the archive (D1-D16)
3. Module structure: targets, the mapping from Rust crates to KMP modules, dependency direction
4. Technology choices and risks (async, HTTP, processes, sandbox, SQLite, vector memory, TUI, WASM, FFI)
5. Engineering rules
6. Native UI embedding with Weft (macOS, Windows, Linux) — deferred (K9)
7. Milestones K0-K11 with exit checks
8. How tasks are tracked

| Milestone | Scope |
|---|---|
| K0 | Foundation: build, toolchain, CI, conventions |
| K1 | Protocol and core loop |
| K2 | Providers |
| K3 | Tools, permissions, sandbox |
| K4 | Storage, archive, memory |
| K5 | Surfaces: CLI, headless, MCP, ACP, app server, run targets |
| K6 | TUI |
| K7 | Extensions and plugins |
| K8 | Context economy, routing, subagents |
| K9 | Native UI embedding (Weft) — deferred (not in this iteration; [#112](https://github.com/pyrlyn/cox/issues/112) is closed) |
| K10 | Desktop clients |
| K11 | Release, Windows parity, quality |

## Tasks

Every task is a GitHub issue; [docs/tasks.md](docs/tasks.md) lists them all. Labels:

- `status:done`: implemented in the archive; the issue is closed and links the archive source. The rewrite still
  re-implements it in the named milestone.
- `status:todo`: left open in the archive (todo cards, open pull requests, open issues).
- `status:new`: work the rewrite needs that the archive never had.
- `area:*`: the part of the code base a task touches.

## License

GNU General Public License v3.0; see [LICENSE](LICENSE). The archive also offered a royalty-free license option;
whether the rewrite keeps it is tracked as an open task.
