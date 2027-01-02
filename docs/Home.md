---
title: cox documentation
tags:
  - cox
  - moc
---

# cox documentation

The map of the vault. cox is a modular terminal coding agent written in Kotlin Multiplatform with Kotlin/Native
as the runtime; start with [[Overview]].

## Start here

- [[Overview]]: what cox is, what works today and what is planned.
- [[Architecture]]: the components and how submissions, events and tool calls flow between them.
- [[modules|Modules]]: every module, what it may depend on and what exists today.
- [[Build]]: the toolchain, the build, the checks and CI.
- [[Usage]]: the `cox` command line, its flags and the configuration files.

## Design, one note per milestone

- [[k0-foundation|K0 Foundation]]: build, toolchain, CI and quality gates.
- [[k1-core-loop|K1 Protocol and core loop]]: the wire contract and the session loop.
- [[k2-providers|K2 Providers]]: the provider wires and the model catalog.
- [[k3-tools|K3 Tools, permissions, sandbox]]: the permission engine, path confinement and the tools.
- [[k4-storage|K4 Storage, archive, memory]]: the SQLite store, checkpoints, rewind and memory.
- [[k5-surfaces|K5 Surfaces]]: config, the command line, headless runs, ACP and the app server.
- [[k5-mcp|K5 MCP]]: the MCP client and server, trust, OAuth and elicitation.
- [[k6-tui|K6 Terminal UI]]: the terminal UI on tessera, rendering and the plain surface.
- [[k7-extensions|K7 Extensions and plugins]]: WebAssembly plugins on kwa, Claude Code compatibility, external
  and cloud agents.
- [[k8-context|K8 Context economy]]: what a tool result costs a request, cut and repeated reads.
- [[k11-telemetry|K11 Telemetry export]]: the optional OpenTelemetry spans, and what never leaves the machine.
- [[k8-subagents|K8 Subagents]]: a task handed to a session of its own, and what that session may do.
- [[k8-repo-map|K8 Repo map]]: the files and what they define, in the cached part of the system prompt.
- [[koog-sidecar|The provider sidecar on Koog]]: the JVM process that can make the provider calls.

## Reference and research

- [[dependencies|Dependency approval list]]: which libraries are in the build, approved or waiting.
- [[archive-analysis|Analysis of the archived Rust implementation]]: what the previous implementation had.
- [[2026-12-27-review-notes|Review notes (2026-12-27)]]: remarks from a code review.

## Plan and repository files

These stay plain Markdown and are linked as files:

- [README.md](../README.md): the project, the stack and the rules.
- [AGENTS.md](../AGENTS.md): commands, layout and rules for working in the repository.
- [docs/plan.md](plan.md): decisions D1-D16, the crate-to-module map, risks and milestones K0-K11.
- [docs/tasks.md](tasks.md): the task list, mirrored by the GitHub issues.
- [toolchain.md](../toolchain.md): the toolchain notes of the repository.
