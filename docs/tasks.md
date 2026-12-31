# Tasks

Every task of the rewrite is a GitHub issue in this repository. Fine-grained archive cards are grouped into one
issue per archive phase (with a checklist), and new work into one issue per milestone, so the tracker stays
readable. Milestones K0-K11 are described in [plan.md](plan.md#7-milestones).

## Remaining work

As of 2026-12-31, milestones K0 to K7 are merged with their exit checks, K9 is deferred, and there is no release yet.
This list puts what is left in priority order; the issues and the design notes hold the detail.

**P1: next**

- [ ] **K8 Context economy, routing, subagents.** Long sessions stay cheap and work can go to subagents. Done when the
  K8 exit check passes; it also covers starting external and cloud agents through `agent(preset: ...)`.
  Source: [#111](https://github.com/pyrlyn/cox/issues/111), [#50](https://github.com/pyrlyn/cox/issues/50),
  [#80](https://github.com/pyrlyn/cox/issues/80), [#93](https://github.com/pyrlyn/cox/issues/93),
  [#96](https://github.com/pyrlyn/cox/issues/96), [#97](https://github.com/pyrlyn/cox/issues/97).

**P2: planned**

- [ ] **K7 gaps.** What a plugin or a Claude Code setup declares also works: file slash commands, plugin skills and
  agents, tool names in hook matchers, the doctor row for external agents. Done when the gaps in the design note are
  closed. Source: [k7-extensions.md](design/k7-extensions.md), [#36](https://github.com/pyrlyn/cox/issues/36),
  [#61](https://github.com/pyrlyn/cox/issues/61), [#82](https://github.com/pyrlyn/cox/issues/82),
  [#101](https://github.com/pyrlyn/cox/issues/101).
- [ ] **K3 follow-ups.** Done when the open tool and sandbox issues are closed: keyring
  ([#120](https://github.com/pyrlyn/cox/issues/120)), cassettes ([#121](https://github.com/pyrlyn/cox/issues/121)),
  tool images ([#122](https://github.com/pyrlyn/cox/issues/122)), Windows confinement
  ([#126](https://github.com/pyrlyn/cox/issues/126)), command wrappers
  ([#128](https://github.com/pyrlyn/cox/issues/128)), the grep engine
  ([#129](https://github.com/pyrlyn/cox/issues/129)), the `bwrap` path
  ([#130](https://github.com/pyrlyn/cox/issues/130)).
- [ ] **Terminal UI on Windows.** Done when [data/shared-builds.json](../data/shared-builds.json) pins a commit of
  tessera's `main` branch and `:tui` builds for `mingwX64`. Depends on tessera merging the inline screen, the kitty
  keyboard and the panel widgets that cox uses. Source: [k6-tui.md](design/k6-tui.md),
  [tessera branch cox-k6](https://github.com/pyrlyn/tessera/tree/cox-k6).
- [ ] **K10 Desktop clients.** Native clients for macOS, Windows and Linux on the shared core. Done when the K10 exit
  check passes. Source: [#113](https://github.com/pyrlyn/cox/issues/113),
  [#42](https://github.com/pyrlyn/cox/issues/42), [#69](https://github.com/pyrlyn/cox/issues/69).
- [ ] **K11 Release, Windows parity, quality.** A first installable release on three systems, with the provider
  sidecar shipped. Done when the K11 exit check passes. Source:
  [#114](https://github.com/pyrlyn/cox/issues/114), [#67](https://github.com/pyrlyn/cox/issues/67),
  [#99](https://github.com/pyrlyn/cox/issues/99), [koog-sidecar.md](design/koog-sidecar.md#left).

**P3: polish**

- [ ] **Stdio framing and patch placement.** Done when a line has a length limit and a hunk with only added lines gives
  a useful result. Source: [review notes](review/2026-12-27-review-notes.md).
- [ ] **Other cards left open in the archive.** Done when each issue in
  [Left open in the archive](#left-open-in-the-archive-statustodo) is finished or closed with a reason.

No pull request is open.

## K6 TUI

The Terminal UI MUST be implemented with [pyrlyn/tessera](https://github.com/pyrlyn/tessera). cox `:tui` is the
agent UI on top of tessera's modules (`tessera-core`, `tessera-terminal`, `tessera-ui`, `tessera-widgets`); do not
build a custom TUI stack. Screen readers and reduced motion are covered in cox by the plain surface. One gap is
left: the Windows (`mingwX64`) terminal. Tessera has a Windows backend on its `main` branch, but the commit cox pins
does not contain it yet; see [Remaining work](#remaining-work). The rewrite checklist is
[#109](https://github.com/pyrlyn/cox/issues/109); open archive TUI work is
[#7](https://github.com/pyrlyn/cox/issues/7).

## K7 Extensions and plugins

WebAssembly plugins MUST be based on [pyrlyn/kwa](https://github.com/pyrlyn/kwa), the Kotlin WebAssembly runtime
built on Kotlin/Native. Do not adopt another WASM engine. The readiness check is done
([k7-extensions.md](design/k7-extensions.md#kwa-readiness-k7a)); the missing pieces are pyrlyn/kwa issues #13 to
#17. The rewrite checklist is [#110](https://github.com/pyrlyn/cox/issues/110); open archive WASM work is
[#36](https://github.com/pyrlyn/cox/issues/36).

## K9 Native UI embedding (Weft)

K9 is Deferred: not in this iteration. [#112](https://github.com/pyrlyn/cox/issues/112) is closed
("do not include in this iteration"). The design stays in [plan.md](plan.md#6-native-ui-embedding-with-weft);
K10 does not depend on K9.

| Group | Label | Issues | Items inside |
|---|---|---|---|
| Done in the archive (closed) | `status:done` | 75 | 659 done cards |
| Left open in the archive | `status:todo` | 27 | 90 checklist items (todo cards, open PRs and issues) |
| New for the rewrite | `status:new` | 12 | 71 tasks |

## Done in the archive (`status:done`)

Closed as completed: the archive implemented these phases. Each issue names the rewrite milestone that
re-implements it and links the archive's `plan.md` and `done.md`.

| Issue | Title | Milestone | Area |
|---|---|---|---|
| [#1](https://github.com/pyrlyn/cox/issues/1) | [archive P0] Scaffold | K0 Foundation | area:build |
| [#21](https://github.com/pyrlyn/cox/issues/21) | [archive P19] v0.2 scoping gates | K0 Foundation | area:docs |
| [#34](https://github.com/pyrlyn/cox/issues/34) | [archive P32] Crate split | K0 Foundation | area:build |
| [#56](https://github.com/pyrlyn/cox/issues/56) | [archive P49] Later scope gates | K0 Foundation | area:docs |
| [#72](https://github.com/pyrlyn/cox/issues/72) | [archive P61] Build speed | K0 Foundation | area:build |
| [#3](https://github.com/pyrlyn/cox/issues/3) | [archive P2] Core loop | K1 Protocol and core loop | area:core |
| [#2](https://github.com/pyrlyn/cox/issues/2) | [archive P1] Provider | K2 Providers | area:provider |
| [#43](https://github.com/pyrlyn/cox/issues/43) | [archive P38] Provider and bash fixes | K2 Providers | area:provider |
| [#44](https://github.com/pyrlyn/cox/issues/44) | [archive P39] Gemini | K2 Providers | area:provider |
| [#46](https://github.com/pyrlyn/cox/issues/46) | [archive P40] Images | K2 Providers | area:provider |
| [#4](https://github.com/pyrlyn/cox/issues/4) | [archive P3] Tools | K3 Tools, permissions, sandbox | area:tools |
| [#5](https://github.com/pyrlyn/cox/issues/5) | [archive P4] Sandbox | K3 Tools, permissions, sandbox | area:sandbox |
| [#24](https://github.com/pyrlyn/cox/issues/24) | [archive P22] Trust | K3 Tools, permissions, sandbox | area:security |
| [#40](https://github.com/pyrlyn/cox/issues/40) | [archive P36] Compound shell commands | K3 Tools, permissions, sandbox | area:security |
| [#74](https://github.com/pyrlyn/cox/issues/74) | [archive P62] Audit fixes (2026-10-07) | K3 Tools, permissions, sandbox | area:security |
| [#76](https://github.com/pyrlyn/cox/issues/76) | [archive P64] Cloud review findings (2026-10-08) | K3 Tools, permissions, sandbox | area:security |
| [#85](https://github.com/pyrlyn/cox/issues/85) | [archive P69] Permission, store and compaction fixes | K3 Tools, permissions, sandbox | area:security |
| [#12](https://github.com/pyrlyn/cox/issues/12) | [archive P10] Memory | K4 Storage, archive, memory | area:memory |
| [#18](https://github.com/pyrlyn/cox/issues/18) | [archive P16] Concurrent sessions on one workspace | K4 Storage, archive, memory | area:storage |
| [#28](https://github.com/pyrlyn/cox/issues/28) | [archive P26] Checkpoints and rewind | K4 Storage, archive, memory | area:storage |
| [#8](https://github.com/pyrlyn/cox/issues/8) | [archive P6] Headless and MCP server | K5 Surfaces | area:cli |
| [#13](https://github.com/pyrlyn/cox/issues/13) | [archive P11] ACP and IDE | K5 Surfaces | area:acp |
| [#19](https://github.com/pyrlyn/cox/issues/19) | [archive P17] Surface leftovers | K5 Surfaces | area:cli |
| [#54](https://github.com/pyrlyn/cox/issues/54) | [archive P47] MCP elicitation | K5 Surfaces | area:mcp |
| [#55](https://github.com/pyrlyn/cox/issues/55) | [archive P48] `trycmd` fixtures for `cox run -p` (done in K5b: all five cases pass through `:cli`'s trycmd harness) | K5 Surfaces | area:cli |
| [#63](https://github.com/pyrlyn/cox/issues/63) | [archive P55] MCP Apps, option (a) | K5 Surfaces | area:mcp |
| [#83](https://github.com/pyrlyn/cox/issues/83) | [archive P68] Run targets | K5 Surfaces | area:cli |
| [#87](https://github.com/pyrlyn/cox/issues/87) | [archive P71] App-server test formatting | K5 Surfaces | area:cli |
| [#88](https://github.com/pyrlyn/cox/issues/88) | [archive T379] Shell completions through the shared crate | K5 Surfaces | area:cli |
| [#6](https://github.com/pyrlyn/cox/issues/6) | [archive P5] TUI (done in K6: the terminal UI and its screen ledger; T5.9, the pointer shape following the cell under the mouse, in K6l) | K6 TUI | area:tui |
| [#16](https://github.com/pyrlyn/cox/issues/16) | [archive P14] TUI presentation (done in K6: glyph sets, colour depth and cell widths; other languages come with `:i18n` in K11) | K6 TUI | area:tui |
| [#17](https://github.com/pyrlyn/cox/issues/17) | [archive P15] Git in the surfaces (done in K6: the branch and its changes in the status line, the `Ctrl+G` diff view) | K6 TUI | area:tui |
| [#20](https://github.com/pyrlyn/cox/issues/20) | [archive P18] TUI resume and the remaining website pages (K6: `cox --resume` opens the UI on the session; the website pages are not in this repository) | K6 TUI | area:tui |
| [#25](https://github.com/pyrlyn/cox/issues/25) | [archive P23] Terminal capabilities (done in K6: one probe with every feature optional, the OSC 11 background query, and `cox doctor` showing each capability, what decided it, and the keybinding conflicts) | K6 TUI | area:tui |
| [#26](https://github.com/pyrlyn/cox/issues/26) | [archive P24] Looks (K6: every K6 screen state has a snapshot, drawn or corrected; the deferred ones are K7, K8 and K10 debts; the SVG captures are not ported) | K6 TUI | area:tui |
| [#27](https://github.com/pyrlyn/cox/issues/27) | [archive P25] Composer and flow (done in K6: the composer and vim keys, the keymap and its files, slash commands, the pickers, the queue) | K6 TUI | area:tui |
| [#29](https://github.com/pyrlyn/cox/issues/29) | [archive P27] Agents you can see (done in K6: the presence records, `/agents` listing the sibling sessions and the background tasks, their rollouts; left for K7: the others as prompt context through the hook; for K8: worktrees and subagent cards) | K6 TUI | area:tui |
| [#31](https://github.com/pyrlyn/cox/issues/31) | [archive P29] Accessibility (done in K6: reduced motion, and the `--plain` screen-reader surface in K6l) | K6 TUI | area:tui |
| [#53](https://github.com/pyrlyn/cox/issues/53) | [archive P46] TUI extras (K6: theme files written back, the theme editor and `Ctrl+E` in `/theme`, the sandboxed, sanitized, debounced `status_line` command and its row; open: the status line on Linux hosts whose only sandbox is Landlock, where it does not run yet) | K6 TUI | area:tui |
| [#9](https://github.com/pyrlyn/cox/issues/9) | [archive P7] Extensions (K7c: `:ext` ported with its tests, the instruction files and skills wired into the session; open: path rules and output styles, which wait for the core and `/output-style`) | K7 Extensions and plugins | area:extensions |
| [#23](https://github.com/pyrlyn/cox/issues/23) | [archive P21] TypeSafe Jev as a decision model (done in K7j: Jev as a plugin, the `risk` and `route` decision points, its provider and priced models) | K7 Extensions and plugins | area:plugins |
| [#35](https://github.com/pyrlyn/cox/issues/35) | [archive P33] WASM plugins (done in K7 on kwa: the manifest and ABI `api = 1`, the host and its functions, discovery, grants and the lifecycle, hooks, tools, provider, event tap, advisor and UI; open: Windows, kwa#16) | K7 Extensions and plugins | area:plugins |
| [#38](https://github.com/pyrlyn/cox/issues/38) | [archive P35] External agents from plugins (Cursor first) (K7e: the command, the stream-json and ACP drivers on the session; open: dispatch through `agent(preset: …)` in K8, the doctor row) | K7 Extensions and plugins | area:plugins |
| [#57](https://github.com/pyrlyn/cox/issues/57) | [archive P50] Gaps found while planning P39–P49 | K7 Extensions and plugins | area:extensions |
| [#60](https://github.com/pyrlyn/cox/issues/60) | [archive P53] Plugin distribution (done in K7u: install and update from git or an https archive, redirects only to https since K7x) | K7 Extensions and plugins | area:plugins |
| [#64](https://github.com/pyrlyn/cox/issues/64) | [archive P56] Cursor Cloud Agents as a background-task backend (K7e: `:cloud-agents`, the `cloud_runs` table and the driver; open: dispatch as a background task in K8) | K7 Extensions and plugins | area:plugins |
| [#81](https://github.com/pyrlyn/cox/issues/81) | [archive P67] Claude Code parity (K7c and K7d: `CLAUDE.md`, `AGENTS.md`, `settings.json` rules and hooks, skills, commands and agents read, hooks fired; open: Claude's tool names in hook matchers, running file commands, agents in K8) | K7 Extensions and plugins | area:extensions |
| [#86](https://github.com/pyrlyn/cox/issues/86) | [archive P70] Kerf IDE plugin contract (done in K7i and K7f: the manifest tables and permission classes, pinned to the archive's schema) | K7 Extensions and plugins | area:plugins |
| [#89](https://github.com/pyrlyn/cox/issues/89) | [archive T380] Kerf least-privilege IDE levels and LSP/DAP entries | K7 Extensions and plugins | area:plugins |
| [#10](https://github.com/pyrlyn/cox/issues/10) | [archive P8] Context economy | K8 Context economy, routing, subagents | area:context |
| [#11](https://github.com/pyrlyn/cox/issues/11) | [archive P9] Routing and subagents | K8 Context economy, routing, subagents | area:core |
| [#30](https://github.com/pyrlyn/cox/issues/30) | [archive P28] Context and cost visibility | K8 Context economy, routing, subagents | area:context |
| [#37](https://github.com/pyrlyn/cox/issues/37) | [archive P34] Subagents | K8 Context economy, routing, subagents | area:core |
| [#47](https://github.com/pyrlyn/cox/issues/47) | [archive P41] LSP diagnostics | K8 Context economy, routing, subagents | area:tools |
| [#48](https://github.com/pyrlyn/cox/issues/48) | [archive P42] Architect/editor modes | K8 Context economy, routing, subagents | area:core |
| [#49](https://github.com/pyrlyn/cox/issues/49) | [archive P43] Repo map | K8 Context economy, routing, subagents | area:context |
| [#51](https://github.com/pyrlyn/cox/issues/51) | [archive P44] Worktrees | K8 Context economy, routing, subagents | area:tools |
| [#52](https://github.com/pyrlyn/cox/issues/52) | [archive P45] Subagent extras | K8 Context economy, routing, subagents | area:core |
| [#70](https://github.com/pyrlyn/cox/issues/70) | [archive P59] Empryo-derived improvements | K8 Context economy, routing, subagents | area:context |
| [#77](https://github.com/pyrlyn/cox/issues/77) | [archive P65] MCP results stay off the prompt until a program prints them | K8 Context economy, routing, subagents | area:context |
| [#78](https://github.com/pyrlyn/cox/issues/78) | [archive P65] Crate docs | K8 Context economy, routing, subagents | area:docs |
| [#79](https://github.com/pyrlyn/cox/issues/79) | [archive P66] prime-agent-derived improvements | K8 Context economy, routing, subagents | area:core |
| [#41](https://github.com/pyrlyn/cox/issues/41) | [archive P37] Native macOS client, M1 | K10 Desktop clients | area:desktop |
| [#58](https://github.com/pyrlyn/cox/issues/58) | [archive P51] Desktop M2 | K10 Desktop clients | area:desktop |
| [#59](https://github.com/pyrlyn/cox/issues/59) | [archive P52] Desktop M3 | K10 Desktop clients | area:desktop |
| [#62](https://github.com/pyrlyn/cox/issues/62) | [archive P54] Voice input | K10 Desktop clients | area:desktop |
| [#68](https://github.com/pyrlyn/cox/issues/68) | [archive P58] Windows desktop client, M1 | K10 Desktop clients | area:windows |
| [#71](https://github.com/pyrlyn/cox/issues/71) | [archive P60] Provider readiness, composer controls and glare | K10 Desktop clients | area:desktop |
| [#75](https://github.com/pyrlyn/cox/issues/75) | [archive P63] Desktop architecture and test hardening | K10 Desktop clients | area:desktop |
| [#14](https://github.com/pyrlyn/cox/issues/14) | [archive P12] Quality and release | K11 Release, Windows parity, quality | area:release |
| [#15](https://github.com/pyrlyn/cox/issues/15) | [archive P13] Observability follow-up | K11 Release, Windows parity, quality | area:observability |
| [#22](https://github.com/pyrlyn/cox/issues/22) | [archive P20] ketch-model release | K11 Release, Windows parity, quality | area:release |
| [#32](https://github.com/pyrlyn/cox/issues/32) | [archive P30] Lean profile and footprint | K11 Release, Windows parity, quality | area:release |
| [#33](https://github.com/pyrlyn/cox/issues/33) | [archive P31] Beta readiness | K11 Release, Windows parity, quality | area:release |
| [#66](https://github.com/pyrlyn/cox/issues/66) | [archive P57] Windows build of the core | K11 Release, Windows parity, quality | area:windows |

## Left open in the archive (`status:todo`)

Open cards from the archive's `todo.md`, its open pull requests and its open issues.

| Issue | Title | Milestone | Area |
|---|---|---|---|
| [#73](https://github.com/pyrlyn/cox/issues/73) | [archive P61] Build speed: open work | K0 Foundation | area:build |
| [#91](https://github.com/pyrlyn/cox/issues/91) | [archive] CI, toolchain and dependency pull requests left open | K0 Foundation | area:ci |
| [#92](https://github.com/pyrlyn/cox/issues/92) | [archive] Decide on the royalty-free license option | K0 Foundation | area:docs |
| [#102](https://github.com/pyrlyn/cox/issues/102) | [archive] Ideas and roadmap items not yet approved | K0 Foundation | area:docs |
| [#45](https://github.com/pyrlyn/cox/issues/45) | [archive P39] Gemini: open work | K2 Providers | area:provider |
| [#94](https://github.com/pyrlyn/cox/issues/94) | [archive #488] Embedded vector memory with a SQLite graph | K4 Storage, archive, memory | area:memory |
| [#95](https://github.com/pyrlyn/cox/issues/95) | [archive #503] Vector index benchmark: qdrant-edge vs SQLite HNSW | K4 Storage, archive, memory | area:memory |
| [#84](https://github.com/pyrlyn/cox/issues/84) | [archive P68] Run targets: open work | K5 Surfaces | area:cli |
| [#98](https://github.com/pyrlyn/cox/issues/98) | [archive #490] Tests for prompt-cache breakpoints and cox mcp tool serving | K5 Surfaces | area:mcp |
| [#7](https://github.com/pyrlyn/cox/issues/7) | [archive P5] TUI: open work | K6 TUI | area:tui |
| [#90](https://github.com/pyrlyn/cox/issues/90) | [archive] Split cox-tui state.rs (3,880 lines) into a state module | K6 TUI | area:tui |
| [#36](https://github.com/pyrlyn/cox/issues/36) | [archive P33] WASM plugins: open work | K7 Extensions and plugins | area:plugins |
| [#39](https://github.com/pyrlyn/cox/issues/39) | [archive P35] External agents from plugins (Cursor first): open work | K7 Extensions and plugins | area:plugins |
| [#61](https://github.com/pyrlyn/cox/issues/61) | [archive P53] Plugin distribution: open work | K7 Extensions and plugins | area:plugins |
| [#65](https://github.com/pyrlyn/cox/issues/65) | [archive P56] Cursor Cloud Agents as a background-task backend: open work | K7 Extensions and plugins | area:plugins |
| [#82](https://github.com/pyrlyn/cox/issues/82) | [archive P67] Claude Code parity: open work | K7 Extensions and plugins | area:extensions |
| [#100](https://github.com/pyrlyn/cox/issues/100) | [archive #492] Plugin HTTP client built outside the guest deadline | K7 Extensions and plugins | area:plugins |
| [#101](https://github.com/pyrlyn/cox/issues/101) | [archive #507] Kotlin PDK audit findings (T69.1-T69.5 in the PR) | K7 Extensions and plugins | area:plugins |
| [#50](https://github.com/pyrlyn/cox/issues/50) | [archive P43] Repo map: open work | K8 Context economy, routing, subagents | area:context |
| [#80](https://github.com/pyrlyn/cox/issues/80) | [archive P66] prime-agent-derived improvements: open work | K8 Context economy, routing, subagents | area:core |
| [#93](https://github.com/pyrlyn/cox/issues/93) | [archive #489] Token savings in tool specs, reads and history | K8 Context economy, routing, subagents | area:context |
| [#96](https://github.com/pyrlyn/cox/issues/96) | [archive #487] History summarization with a cross-session brief | K8 Context economy, routing, subagents | area:context |
| [#97](https://github.com/pyrlyn/cox/issues/97) | [archive #486] Agent context caching (MCP memo, cache-safety tests) | K8 Context economy, routing, subagents | area:context |
| [#42](https://github.com/pyrlyn/cox/issues/42) | [archive P37] Native macOS client, M1: open work | K10 Desktop clients | area:desktop |
| [#69](https://github.com/pyrlyn/cox/issues/69) | [archive P58] Windows desktop client, M1: open work | K10 Desktop clients | area:windows |
| [#67](https://github.com/pyrlyn/cox/issues/67) | [archive P57] Windows build of the core: open work | K11 Release, Windows parity, quality | area:windows |
| [#99](https://github.com/pyrlyn/cox/issues/99) | [archive #491] Flaky telemetry span contract test | K11 Release, Windows parity, quality | area:observability |

## New for the rewrite (`status:new`)

One issue per milestone with a task checklist; an item becomes its own issue when work on it starts.
[#112](https://github.com/pyrlyn/cox/issues/112) is closed and K9 is Deferred. A milestone's issue is closed by
the pull request that passes its exit check.

| Issue | Title | Milestone | Area |
|---|---|---|---|
| [#103](https://github.com/pyrlyn/cox/issues/103) | K0 Foundation: rewrite tasks (done, [#117](https://github.com/pyrlyn/cox/pull/117)) | K0 Foundation | area:build, area:ci, area:docs |
| [#104](https://github.com/pyrlyn/cox/issues/104) | K1 Protocol and core loop: rewrite tasks (done, [k1-core-loop.md](design/k1-core-loop.md)) | K1 Protocol and core loop | area:core |
| [#105](https://github.com/pyrlyn/cox/issues/105) | K2 Providers: rewrite tasks (wires, catalog and cassettes done, [k2-providers.md](design/k2-providers.md); the HTTP engine `KitTransport` added; the keyring and the environment lookup open in [#120](https://github.com/pyrlyn/cox/issues/120)) | K2 Providers | area:provider |
| [#106](https://github.com/pyrlyn/cox/issues/106) | K3 Tools, permissions, sandbox: rewrite tasks (ported: permission engine, confinement, sandbox and command runner on macOS and Linux, patch and search engines, syntax trees and the core tools, [k3-tools.md](design/k3-tools.md); open: `web_fetch` [#120](https://github.com/pyrlyn/cox/issues/120), Windows [#126](https://github.com/pyrlyn/cox/issues/126), session wiring [#127](https://github.com/pyrlyn/cox/issues/127) (done in K5b but for `Answers.Surface`, which comes with the TUI), [#128](https://github.com/pyrlyn/cox/issues/128), [#129](https://github.com/pyrlyn/cox/issues/129), [#130](https://github.com/pyrlyn/cox/issues/130)) | K3 Tools, permissions, sandbox | area:sandbox, area:security, area:tools |
| [#107](https://github.com/pyrlyn/cox/issues/107) | K4 Storage, archive, memory: rewrite tasks (done: SQLite with FTS5 and migrations, the usage ledger and `cox stats`, the tool-output archive and `expand`, checkpoints and rewind with git snapshots, session locks between processes, the change feed, `:memory` with its tools and the budgeted index, the loop writing the rollout index, [k4-storage.md](design/k4-storage.md); installing them in a session comes with K5; Windows [#126](https://github.com/pyrlyn/cox/issues/126)) | K4 Storage, archive, memory | area:memory, area:storage |
| [#108](https://github.com/pyrlyn/cox/issues/108) | K5 Surfaces: rewrite tasks (done: `:config` and `cox config`; `:session` and `cox run -p` with `--json-schema`, the archive's `run_*` fixtures; `cox sessions`; MCP in the session, `cox mcp` with the conformance tests and #98, `--on`, `cox doctor`, `cox completions` (#88); `:jsonrpc`, `:acp` and `cox acp` with the ACP conformance tests, `:mcp` on `:jsonrpc`; `:app` and `cox app-server --stdio`; `:serve`, [k5-surfaces.md](design/k5-surfaces.md)) | K5 Surfaces | area:acp, area:cli, area:mcp |
| [#109](https://github.com/pyrlyn/cox/issues/109) | K6 TUI: rewrite tasks (done: the archive's screen snapshots and their ledger, whose exit check places all 107 (43 drawn, 37 corrected, 27 deferred to K7, K8 and K10); `:render`; the terminal layer on tessera's inline screen on macOS and Linux; the state, cells, status line and frame, and `cox` without `run` opening the UI; the approval and question modals, the pickers, the agents and context overlays, the `Ctrl+G` diff view and rewind, theme files and the theme editor, the presence records of the sibling sessions, OSC 8 links, the OSC 11 background query, the `status_line` command, the `doctor` rows, `/fork` and `/handoff` into child sessions, turn marks kept on resume, [k6-tui.md](design/k6-tui.md#exit-check-k6x); the `--plain` screen-reader surface and the pointer shape under the mouse ([k6-tui.md](design/k6-tui.md#plain-surface-and-pointer-k6l)); open: the status line on Landlock-only Linux hosts, the handoff summary (with compaction, K8); the Windows terminal is a tessera gap (the plain surface runs there); one event fold shared with the app Timeline moved to K10) | K6 TUI | area:tui |
| [#110](https://github.com/pyrlyn/cox/issues/110) | K7 Extensions and plugins: rewrite tasks (done: K7a–K7k and K7x in one tree, the exit check passing for the archive's example plugins, Jev and a Claude Code setup, [k7-extensions.md](design/k7-extensions.md#exit-check-k7x); open: dispatching the Cursor and Cursor Cloud agents (K8), the doctor's external agent row, Claude's tool names in hook matchers, plugin `[[skills]]` and `[[agents]]`, Windows (kwa#16), the Kotlin example (kwa#13, kwa#14)) | K7 Extensions and plugins | area:extensions, area:plugins |
| [#111](https://github.com/pyrlyn/cox/issues/111) | K8 Context economy, routing, subagents: rewrite tasks | K8 Context economy, routing, subagents | area:context, area:core, area:tools |
| [#112](https://github.com/pyrlyn/cox/issues/112) | K9 Native UI embedding (Weft): rewrite tasks (closed, deferred: not in this iteration) | K9 Native UI embedding (Weft) — Deferred | area:ui-embedding |
| [#113](https://github.com/pyrlyn/cox/issues/113) | K10 Desktop clients: rewrite tasks | K10 Desktop clients | area:desktop, area:windows |
| [#114](https://github.com/pyrlyn/cox/issues/114) | K11 Release, Windows parity, quality: rewrite tasks | K11 Release, Windows parity, quality | area:core, area:evals, area:observability, area:release, area:windows |
