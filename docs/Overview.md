---
title: Overview
tags:
  - cox
  - overview
---

# Overview

cox is a modular terminal coding agent. It is a rewrite, in Kotlin Multiplatform with Kotlin/Native as the
runtime, of an earlier Rust implementation that is archived at
[pyrlyn-archive/cox](https://github.com/pyrlyn-archive/cox). The archive is the behavioural reference: its
scenarios, cassettes and security regressions are the parity bar, and [[archive-analysis]] records what it had.

The design is one agent core with several ways to use it. `Submission` values go into the session loop and typed
`Event` values come out; every surface reads the same event stream. [[Architecture]] describes the parts.

## Who it is for

- People who want a coding agent in the terminal: the interactive terminal UI, or the line-based `--plain`
  surface for screen readers.
- Automation: `cox run -p` runs one headless turn with text, JSON or streamed JSON output.
- Editors and other agents: `cox acp` is an Agent Client Protocol server on stdio, `cox mcp` serves the built-in
  tools over MCP, and `cox app-server --stdio` serves sessions to a remote desktop app.

## Current state

Work goes milestone by milestone, K0 to K11, each with an exit check ([docs/plan.md](plan.md)). The design note
of each milestone says what was ported, what differs from the archive and what it left for later. "Merged"
below means the milestone's work is on `main`.

| Milestone | Scope | State |
|---|---|---|
| K0 | Build, toolchain, CI, conventions | Merged: [[k0-foundation]] |
| K1 | Protocol and core loop | Merged: [[k1-core-loop]] |
| K2 | Providers | Merged: [[k2-providers]] |
| K3 | Tools, permissions, sandbox | Merged: [[k3-tools]] |
| K4 | Storage, archive, memory | Merged: [[k4-storage]] |
| K5 | Surfaces: CLI, headless, MCP, ACP, app server, run targets | Merged: [[k5-surfaces]], [[k5-mcp]] |
| K6 | Terminal UI | Merged: [[k6-tui]] |
| K7 | Extensions and plugins | Merged; the gaps its exit check left are listed in [[k7-extensions#Exit check (K7x)\|the K7 exit check]] |
| K8 | Context economy, routing, subagents | Planned |
| K9 | Native UI embedding (Weft) | Deferred |
| K10 | Desktop clients | Planned |
| K11 | Release, Windows parity, quality | Planned |

What that means in practice:

- The `cox` binary opens sessions: the terminal UI, headless runs, the plain surface, the ACP server, the MCP
  server and the app server on stdio. [[Usage]] lists the commands.
- The build compiles and links `macosArm64`, `linuxX64` and `mingwX64`. The terminal UI and WebAssembly plugins
  exist on macOS and Linux only, because kwa has no `mingwX64` target yet and the pinned tessera commit does not
  contain tessera's Windows backend ([remaining work](tasks.md#remaining-work)); on Windows a bare `cox`
  says the terminal UI is not built yet and the plugin loader says plugins are not available.
- There is no packaged release. Running cox means building it from source ([[Build]]).
- The module rows `:i18n`, `:provider-gemini`, `:telemetry`, `:voice`, `:bridge` and `:weft` in [[modules]] are
  plans; those modules do not exist yet.

> [!note]
> The status paragraph in the root [README.md](../README.md) still describes the K4 state. The table above
> follows the design notes and the code.

## Related pyrlyn projects

cox builds three other pyrlyn repositories from source, at the commits pinned in
[data/shared-builds.json](../data/shared-builds.json):

| Repository | Used for | Used by |
|---|---|---|
| [pyrlyn/packages](https://github.com/pyrlyn/packages) (`pyrlyn-kit`) | Command-line parsing, TOML and YAML, files, processes, HTTP, database drivers | Modules name one as `pyrlyn.kit:<module>` |
| [pyrlyn/tessera](https://github.com/pyrlyn/tessera) | The terminal UI library | `:tui` only |
| [pyrlyn/kwa](https://github.com/pyrlyn/kwa) | The WebAssembly engine | `:plugin-host` only |

[[dependencies]] says which libraries are in the build, which are approved and how the pinned builds are
consumed.

## License

GNU General Public License v3.0; see [LICENSE](../LICENSE).
