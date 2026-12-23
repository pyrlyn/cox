---
title: "Analysis of the archived Rust implementation"
tags:
  - cox
  - research
---

# Analysis of the archived Rust implementation

Source: [pyrlyn-archive/cox](https://github.com/pyrlyn-archive/cox) at `1e4aa23` ("ci: SKIP_CI_TESTS skips only
the test-running steps (#502)"), archived and read-only; last push 2026-11-02. Studied 2026-12-03: `README.md`,
`plan.md` (2,240 lines, 73 phases, 168 plan amendments), `done.md` (14,461 lines), `todo.md`, `roadmap.md`,
`ideas.md`, `handoff.md`, `docs/`, the crate layout, 18 issues and 48 open pull requests.

## Size

| Part | Size |
|---|---|
| Rust workspace | 37 crates, about 240,000 lines; largest: `cox-core` 30k, `cox-app` 24k, `cox` (CLI) 23k, `cox-tools` 18k, `cox-tui` 17k |
| Tests | about 2,700 Rust test functions, 169 `insta` snapshots, Python evals under `evals/` |
| macOS desktop | SwiftUI app over UniFFI (`cox-ffi`), 6 Swift packages, about 48,500 lines of Swift |
| Windows desktop | Started only: `desktop/windows/` with 23 files |
| Plugins | WASM plugins over extism and wasmtime; Rust, Go and Kotlin SDKs; examples in Rust, Go, Kotlin, Dart; Jev decision-model plugin |
| CI | GitHub Actions: `ci.yml`, `release.yml`, `desktop-build.yml`, `nightly.yml` and others |

## What is implemented (merged on archive main)

- Core: the `Submission` to `Event` state machine, turn loop, context assembly, permission engine, routing by
  tier, compaction and microcompaction, archive and `expand`, dedup, deferred tools with `tool_search`, subagents
  (named, capped, messaging), background tasks, `/goal`-style autonomy partly (P66).
- Providers: Anthropic Messages, OpenAI Responses and Chat, Gemini, scripted and replay providers, images,
  prompt caching, model catalog from models.dev.
- Tools: the core eight, diff-shaped edits, `apply_patch`, sandboxed `bash`, grep and glob, tree-sitter outlines,
  web fetch with private-address refusal, LSP diagnostics, repo map, worktrees, architect/editor modes.
- Safety: Seatbelt, bubblewrap, Landlock plus seccomp; project config can only tighten rules; three rounds of
  audit fixes (P62, P64, P69) closed.
- Storage: one SQLite file with FTS5, usage ledger and `cox stats`, checkpoints and rewind, concurrent sessions.
- Surfaces: TUI (ratatui, inline viewport, themes, accessibility, Kitty keys, git status), `cox run -p`
  (text, json, stream-json), ACP for Zed and JetBrains, MCP client and server with OAuth and elicitation, an app
  server (`cox-serve`), run targets over ssh, Docker, Lima and Colima, local voice input.
- Extensions: Claude Code and Codex compatibility (AGENTS.md, CLAUDE.md, skills, commands, agents, hooks,
  `.claude/settings.json`), WASM plugins with grants, status segments, deferred tools, providers, desktop widgets
  and a plugin canvas; external agents (Cursor) and Cursor Cloud Agents as a background backend.
- macOS desktop M1-M3: sessions, transcript, approvals, review, settings, terminal and browser panes, menu-bar
  extra, best-of-n across models, ACP sessions of other agents, a Debug DMG built on CI.

## What is in progress (open pull requests, not merged)

- 11 pull requests without CI failures: CI fail-fast (#506), dependency bumps (#505, #504, #499, #498, #497,
  #483), the qdrant-edge vs SQLite HNSW benchmark (#503), the signed release DMG with Sparkle (#467), the design for
  GitHub Actions runs and schedules (T67.13, #432) and five more hook events (T67.3, #410).
- 30 pull requests with CI failures, among them: token savings in tool specs, reads and history (#489), the
  `state.rs` split series (#437, #443-#451), Jev eval E2 and live fixtures (#458, #461),
  the plugin canvas hand check (#463, #464), Claude Code parity cards (T67.5, T67.7, T67.11 in #417-#433), the
  process-tree kill path (T57.5, #425), build-speed work (#496, #500, #501), license changes (#493, #495).
- 2 pull requests with no checks at all: the Jev route advisor (#457) and the Jev user guide (#459).
- 5 drafts: Kotlin PDK audit (#507), cache tests (#490), vector memory with Qdrant Edge (#488), history
  summarization (#487), agent context caching (#486).

## What is not done

77 cards are still open in `todo.md`:

- Windows: the core build (10 cards in P57) and the whole Windows desktop client (29 cards in P58).
- Release: Developer ID signing, notarization, Sparkle, bundled CLI and Homebrew cask (T37.32, T37.32.2); the
  performance budget suite (T37.33).
- Plugins: freezing the ABI `api = 1` and publishing the plugin API, Rust SDK and Go SDK (T53.5-T53.9); Jev evals
  and guide (T33.40.x); the plugin canvas pane (T33.47.8).
- Claude Code parity: `/goal` surfaces, path-scoped rules, leaving Plan mode with approval, Auto-mode risk judge,
  MCP resources and prompts, `--json-schema`, output styles, GitHub Action design (P67).
- TUI: the parity between the TUI's event fold and the app `Timeline` (T5.10-T5.13, issue #116), the `state.rs`
  split (issue #118).
- Others: repo-map bench (T43.6), heartbeat re-entry (T66.13), live checks that need a paid key (T35.10, T39.7,
  T56.10), the Connect to Target sheet and Windows targets (P68), build-speed cards (P61).

## Main gaps for a full implementation

1. Windows is not supported: no Windows core build, no sandbox story beyond D7's warning, no desktop client.
2. Nothing was released as a signed, installable product: no notarized DMG, no Sparkle feed, no Homebrew cask,
   no Windows installer; the plugin ABI was never frozen.
3. CI on main was not trustworthy at archive time: tests were being skipped (`SKIP_CI_TESTS`), macOS jobs depended
   on a self-hosted runner, and 30 of 48 open pull requests had failing checks.
4. Two UI code bases with duplicated logic: the TUI's event fold and the app's `Timeline` drifted (issue #116),
   and each desktop needed its own view layer. No UI format an agent can read and control, beyond a static HTML
   canvas.
5. Vector memory, history summarization and the larger token-saving work stayed in drafts.
6. Linux has no desktop client.

These gaps are the `status:new` issues of the rewrite; the archive's finished work is the parity bar.
