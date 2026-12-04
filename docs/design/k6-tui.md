# K6 Terminal UI

K6 rebuilds the archive's terminal UI (`crates/cox-tui`, `crates/cox-render`) on
[pyrlyn/tessera](https://github.com/pyrlyn/tessera). The exit check in [plan.md](../plan.md) is "a snapshot for
every archive screen state". This page records how the port is built and where it differs from the archive. It
grows with each pull request of the milestone.

## Slices

| Slice | What | Pull request |
|---|---|---|
| K6a | tessera from its pin, the archive's 107 screen snapshots as fixtures, this design | this pull request |
| K6r | `:render`: themes, glyphs, colour depth, the styled document, markdown, highlighting, the diff model and its lines | |
| K6t | The inline viewport and the kitty keyboard protocol in tessera; the `:tui` terminal layer on them: the loop, terminal capabilities and escapes, keymap, slash commands, composer and vim, the screen ledger | |
| K6c | The state, its event fold, cells, the status line and the frame; `cox` without a prompt opens the UI | |
| K6d+ | Modals, pickers, overlays, the diff view and git status, agents and tasks, themes and the theme editor, in parallel slices over K6c | |
| K6x | All of the above in one tree and the exit check | |

K6r and K6t share no file, so they run side by side; everything after them builds on both.

## Which archive screens K6 owns

Of the 107 snapshots, 79 show K6 features (21 of them draw data another milestone produces, which K6 tests feed
as events). The other 28 exist only because of a later feature, and the ledger defers them to it:

| Milestone | Snapshots | Why |
|---|---|---|
| K7 | 17: plugin grants and removal, plugin widgets, plugin status segments, panel and overlay, plugin-rendered cells, the `/plugin new` language picker | WASM plugins |
| K8 | 9: `/mode architect`, the `[architect]` badge, subagent messages, approvals and questions relayed from a subagent, `@agent` in the picker, `/refine`, the worktree marker and last-message line on agent cards | subagents, modes, worktrees, `/refine` |
| K10 | 1: the push-to-talk status row | voice |

Decided by Ivan on 2026-12-04: the exit check covers the K6 screens, and the deferred ones are the debts of the
milestones named above.

The MCP elicitation question (`question_modal_labels_mcp_server`) is K6's: the modal is a K6 widget and
elicitation exists since K5.

## The exit check is a ledger

`mise run fixtures:import` copies every insta snapshot the archive's terminal UI kept (107 files from
`crates/cox-tui/src/snapshots`, `tests/it/snapshots` and `tests/snapshots`) into `fixtures/tui/`, byte for byte.
`ScreenLedgerTest` in `:tui` reads that folder and fails unless every snapshot is either

- drawn by a test of `:tui` from the same scene at the same size, with the same text, or
- listed in the ledger's deferrals with the milestone that brings the feature it shows and the reason.

While the milestone is under way a snapshot may also be marked as not drawn yet; the exit check pull request
removes that state, so at the end every snapshot is drawn or deferred. A snapshot can not be skipped silently, and
a new one imported from the archive fails the build until it is placed.

Most snapshots are plain text (the archive's `buffer_to_string`: every row's symbols, trailing spaces trimmed).
Twelve are ratatui's `Buffer` debug form, kept because their point is each cell's colour under dark, light and no
colour; the two daltonized ones append each row's distinct RGB colours. `:tui` writes the same forms from tessera's
buffer, so the comparison is exact.

## How tessera is consumed

tessera is not published to Maven Central yet, so it is an included build like the kit: `data/shared-builds.json`
pins it by commit and `scripts/shared_builds.py` checks it out under `build/shared/tessera` (its root build,
included as `.`). A module names it as `io.github.pyrlyn:tessera-widgets`.

tessera has no `mingwX64` target ([dependencies.md](dependencies.md)), and no JVM target. So:

- `:tui` keeps the convention's targets, but only `posixMain` depends on tessera. Everything that does not draw
  (the state, the update function, the keymap, the commands) is common code with JVM tests; the view and the
  terminal loop are POSIX code with native tests.
- On Windows `cox` without a prompt says that the terminal UI is not built for Windows yet, as it does today on
  every target.

## Modules

- `:render` (common): the UI-neutral model the archive's `cox-render` was. Styled lines with semantic roles, the
  markdown and diff models, themes and colours, glyphs, links. No tessera type: the desktop clients of K10 draw
  the same model.
- `:tui`: the state and update function (common), and the view, the inline viewport and the terminal loop on
  tessera (POSIX).

The archive's terminal UI did not use `cox-app`: it folded the session's events itself. The `:app` timeline fold
and controller that [modules.md](modules.md) placed in K6 serve the desktop clients, so they move to K10.

## Inline viewport

The archive ran ratatui with `Viewport::Inline`: finished cells are printed into the terminal's own scrollback
with `insert_before`, and only the live area at the bottom (the running cell, the composer, the status line) is
redrawn. tessera draws a whole screen (alternate screen, absolute positions). [tasks.md](../tasks.md) forbids a
custom TUI stack and makes tessera's gaps tessera's work, so the inline viewport is a tessera change: an inline mode
that keeps a live region of a given height at the bottom and prints lines above it into the scrollback. cox pins the
commit that has it ([dependencies.md](dependencies.md) section 5) until that change is merged in tessera.
Decided by Ivan on 2026-12-04: the change is pushed as a branch of pyrlyn/tessera, and cox pins that branch's
commit until Ivan merges it.

The archive's loop selected over input, the session's events, a 100 ms tick and a feed of answers to the UI's
questions. tessera's terminal blocks in `poll()` and has no wake-up from another thread, so the `:tui` loop polls
the terminal with a short timeout and drains a channel of session events and answers on each pass; the 100 ms tick
stays the animation clock. A wake-up from another thread would remove the polling; it is a tessera change for later.

## Highlighting

The archive highlighted fenced code, file output and diffs with syntect and two-face's Sublime grammars. cox already
compiles tree-sitter grammars into `:syntax` (for `read` outlines and the shell risk classifier), so highlighting
runs on tree-sitter highlight queries there, vendored by `scripts/grammars.py` like the grammars themselves.
`:render` declares the highlighter it needs and `:syntax` provides it; on the JVM test bed `:render` tests run with
a scripted highlighter. A language without a grammar is printed plain, as the archive printed a language syntect
did not know. The Dockerfile grammar, which a snapshot uses, is added; adding more is a binary-size choice.

## Terminal features tessera does not have yet

| Feature | Where it lives for now |
|---|---|
| Inline viewport | a tessera change (above) |
| Kitty keyboard protocol (tells `Ctrl+Enter` from `Enter`) | a tessera change: its `InputDecoder` has no `CSI u` |
| OSC 8 links | tessera's cells have no link; `:tui` writes OSC 8 around the marked ranges when it prints a frame |
| OSC 52, OSC 9 and 777, OSC 9;4, OSC 22 | raw writes through tessera's `Terminal.write`, in `:tui` |
| Windows terminal | tessera has no `mingwX64` target |
| Screen reader | the archive used a separate plain surface (`--plain`), not the TUI; it is ported as such |
