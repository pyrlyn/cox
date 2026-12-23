---
title: Architecture
tags:
  - cox
  - architecture
---

# Architecture

cox is one Gradle build of Kotlin Multiplatform modules under [modules/](../modules). This note shows how they
fit together. The rules for which module may depend on which, and one line per module, are in [[modules]]; the
reasons behind each milestone's design are in the notes linked from [[Home]].

## Components

```mermaid
flowchart TD
    subgraph Surfaces
        CLI[":cli: the cox executable, headless runs, plain surface"]
        TUI[":tui: terminal UI on tessera"]
        ACP[":acp: Agent Client Protocol server"]
        APP[":app and :serve: app server"]
    end
    SESSION[":session: session assembly"]
    CORE[":core: session loop, no I/O"]
    PROTOCOL[":protocol: Submission, Event, interfaces"]
    subgraph Implementations
        PROVIDERS[":provider, :provider-anthropic, :provider-openai, :provider-sidecar"]
        TOOLS[":tools over :sandbox, :patch, :search, :syntax"]
        STORE[":store and :memory: SQLite"]
        EXT[":mcp, :ext, :plugin-host, :cloud-agents, :target"]
    end
    CLI --> TUI
    CLI --> ACP
    CLI --> APP
    Surfaces -- Submission --> SESSION
    SESSION -- Event --> Surfaces
    SESSION --> CORE
    CORE --> PROTOCOL
    SESSION --> Implementations
    Implementations -. implement .-> PROTOCOL
```

- **`:protocol`** holds every type that crosses a module boundary: `Submission`, `Event`, `Content`, errors, and
  the interfaces `Provider`, `Tool`, `Hook` and `Store`
  ([modules/protocol](../modules/protocol/src/commonMain/kotlin/cox/protocol)).
- **`:core`** is the agent loop: turns, context assembly, the permission decision, routing and budgets
  ([Session.kt](../modules/core/src/commonMain/kotlin/cox/core/Session.kt)). It does no I/O; it reaches the
  world only through the interfaces of `:protocol`.
- **Implementations** of those interfaces live in their own modules: the provider wires, the built-in tools,
  the SQLite store, memory, MCP, extensions and the plugin host.
- **`:session`** assembles a session from them: provider, tools over the host's files, shell and sandbox,
  store, lock, checkpoints, memory, MCP servers, skills, hooks, plugins and external agents.
- **Surfaces** open a session through `:session` and consume its events. `:cli` is the `cox` executable and
  may depend on any module; nothing depends on it.

## A turn

1. A surface submits a `Submission` (for example a `UserTurn`) with `Session.submit`. The caller's coroutine
   runs the turn; the session starts no coroutine of its own, and one turn runs at a time.
2. `:core` assembles the request and streams it from the `Provider`, which returns a cold flow of provider
   events.
3. Tool calls in the answer are announced and gated one after another by the permission decision: allow, deny
   or ask. An ask is an event; its answer comes back as a submission.
4. Allowed calls run as a batch. Results are reported in the model's order whatever order they finished in.
5. Every event the session emits is appended to the rollout, folded into the session's history and sent on
   the event channel, in that order. The surface reads `Session.events`.

Details and the differences from the archive are in [[k1-core-loop#Decisions]].

## Key decisions

| Decision | Reason given in the design notes | Where |
|---|---|---|
| State is a fold of events | Resume applies the rollout's events to a fresh history, so a resumed session assembles the same request as the live one without a second code path | [[k1-core-loop#Decisions]] |
| Cancellation is the interrupt | Cancelling the coroutine that submitted a turn ends it `Interrupted`; providers and tools take no cancellation token | [[k1-core-loop#Decisions]] |
| `:core` does no I/O | If `:core` is about to open a socket, a file or a process, the code is in the wrong module | [[modules#The rule]] |
| The module table is the build's rule | `./gradlew checkModuleGraph` reads the table in [[modules]] and fails on any other edge, so the design note and the build cannot drift apart | [[modules#The rule]] |
| A tool never opens a path itself | Tools read and write through the `ConfinedFiles` of `:sandbox`, with the roots of the call's workspace | [[k3-tools#File access is an interface, the guard is not]] |
| One HTTP stack | MCP and the plugin host send through `:provider`'s HTTP seam | [[k5-mcp#One HTTP stack]] |
| One JSON-RPC layer | MCP and ACP share `:jsonrpc`, so neither protocol depends on the other | [[k5-mcp#The JSON-RPC layer is written here]] |
| The terminal UI only on tessera, plugins only on kwa | `:tui` is the only module that depends on tessera and `:plugin-host` the only one that depends on kwa | [[modules#Table]] |
| Provider calls may go through a JVM sidecar | `cox run`, `cox acp` and the terminal UI route provider calls through the Koog sidecar when a JVM and the jar are found, and use the native wires otherwise | [[koog-sidecar]] |

## Storage

`:store` is one SQLite file: sessions and rollouts, the usage ledger, the tool-output archive, full-text
search, checkpoints, memory entries and cloud runs. The schema is SQLDelight
([modules/store/src/commonMain/sqldelight](../modules/store/src/commonMain/sqldelight)) with numbered
migrations. See [[k4-storage]].

## Platform code

Every module targets `macosArm64`, `linuxX64` and `mingwX64`, plus a `jvm` target that only runs tests.
Platform code goes in `macosMain`, `linuxMain` and `mingwMain`, and in `posixMain` for what macOS and Linux
share. Native interop uses cinterop definitions under `src/nativeInterop/cinterop` in `:cli`, `:sandbox`,
`:serve` and `:syntax`. `:provider-sidecar-jvm` is the only module built for the JVM alone.
