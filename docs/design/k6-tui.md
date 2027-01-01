---
title: "K6 Terminal UI"
tags:
  - cox
  - spec
---

# K6 Terminal UI

K6 rebuilds the archive's terminal UI (`crates/cox-tui`, `crates/cox-render`) on
[pyrlyn/tessera](https://github.com/pyrlyn/tessera). The exit check in [plan.md](../plan.md) is "a snapshot for
every archive screen state". This page records how the port is built and where it differs from the archive. It
grows with each pull request of the milestone.

## Slices

| Slice | What | Pull request |
|---|---|---|
| K6a | tessera from its pin, the archive's 107 screen snapshots as fixtures, this design | [#143](https://github.com/pyrlyn/cox/pull/143) |
| K6r | `:render`: themes, glyphs, colour depth, the styled document, markdown, highlighting, the diff model and its lines | [#144](https://github.com/pyrlyn/cox/pull/144) |
| K6t | The inline viewport and the kitty keyboard protocol in tessera; the `:tui` terminal layer on them: the loop, terminal capabilities and escapes, keymap, slash commands, composer and vim, the screen ledger | [#145](https://github.com/pyrlyn/cox/pull/145) |
| K6c | The state, its event fold, cells, the status line and the frame; `cox` without a prompt opens the UI | [#147](https://github.com/pyrlyn/cox/pull/147) |
| K6v | The full-screen `Ctrl+G` diff view and the rewind timeline | [#148](https://github.com/pyrlyn/cox/pull/148) |
| K6m | The approval and question modals: edit, the proposed diff, free-text answers, the MCP elicitation label, prompts waiting in turn | [#149](https://github.com/pyrlyn/cox/pull/149) |
| K6o | The agents, rollout and context overlays, the theme editor, the user's theme files | [#150](https://github.com/pyrlyn/cox/pull/150) |
| K6p | The pickers: `@` files, the `/` palette, sessions nested under their parent, `/theme`, `git` completion, ranked as the archive ranked them | [#151](https://github.com/pyrlyn/cox/pull/151) |
| K6s | Presence records: every session writes one, `/agents` lists the sibling sessions and opens their rollouts | [#153](https://github.com/pyrlyn/cox/pull/153) |
| K6e | Terminal extras: OSC 8 links, the OSC 11 background query, the `status_line` command, the `doctor` rows, fork and handoff into child sessions, turn marks on resume | [#154](https://github.com/pyrlyn/cox/pull/154) |
| K6l | The `--plain` screen-reader surface; the pointer shape follows the cell under the mouse | [#155](https://github.com/pyrlyn/cox/pull/155) |
| K6x | All of the above in one tree and the exit check | |

K6r and K6t share no file, so they run side by side; everything after them builds on both.

## Which archive screens K6 owns

Of the 107 snapshots, 80 show K6 features (21 of them draw data another milestone produces, which K6 tests feed
as events, and one is the MCP elicitation modal below). The other 27 exist only because of a later feature, and the
ledger defers them to it:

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

While the milestone was under way a snapshot could also be marked as not drawn yet; the exit check (K6x) removed
that state, so every snapshot is drawn, corrected or deferred. A snapshot can not be skipped silently, and a new
one imported from the archive fails the build until it is placed.

Most snapshots are plain text (the archive's `buffer_to_string`: every row's symbols, trailing spaces trimmed).
Twelve are ratatui's `Buffer` debug form, kept because their point is each cell's colour under dark, light and no
colour; the two daltonized ones append each row's distinct RGB colours. `:tui` writes the same forms from tessera's
buffer, so the comparison is exact.

## How tessera is consumed

tessera is not published to Maven Central yet, so it is an included build like the kit: `data/shared-builds.json`
pins it by commit and `scripts/shared_builds.py` checks it out under `build/shared/tessera` (its root build,
included as `.`). A module names it as `io.github.pyrlyn:tessera-widgets`.

tessera has no `mingwX64` target ([[dependencies|dependencies.md]]), and no JVM target. So:

- `:tui` keeps the convention's targets, but only `posixMain` depends on tessera. Everything that does not draw
  (the state, the update function, the keymap, the commands) is common code with JVM tests; the view and the
  terminal loop are POSIX code with native tests.
- On Windows `cox` without a prompt says that the terminal UI is not built yet and points at `cox run -p`.

## Modules

- `:render` (common): the UI-neutral model the archive's `cox-render` was. Styled lines with semantic roles, the
  markdown and diff models, themes and colours, glyphs, links. No tessera type: the desktop clients of K10 draw
  the same model.
- `:tui`: the state and update function (common), and the view, the inline viewport and the terminal loop on
  tessera (POSIX).

The archive's terminal UI did not use `cox-app`: it folded the session's events itself. The `:app` timeline fold
and controller that [[modules|modules.md]] placed in K6 serve the desktop clients, so they move to K10.

## Inline viewport

The archive ran ratatui with `Viewport::Inline`: finished cells are printed into the terminal's own scrollback
with `insert_before`, and only the live area at the bottom (the running cell, the composer, the status line) is
redrawn. tessera draws a whole screen (alternate screen, absolute positions). [tasks.md](../tasks.md) forbids a
custom TUI stack and makes tessera's gaps tessera's work, so the inline viewport is a tessera change: an inline mode
that keeps a live region of a given height at the bottom and prints lines above it into the scrollback. cox pins the
commit that has it ([[dependencies|dependencies.md]] section 5) until that change is merged in tessera.
Decided by Ivan on 2026-12-04: the change is pushed as a branch of pyrlyn/tessera, and cox pins that branch's
commit until Ivan merges it.

The archive's loop selected over input, the session's events, a 100 ms tick and a feed of answers to the UI's
questions. tessera's terminal blocks in `poll()` and has no wake-up from another thread, so the `:tui` loop polls
the terminal with a short timeout and drains a channel of session events and answers on each pass; the 100 ms tick
stays the animation clock. A wake-up from another thread would remove the polling; it is a tessera change for later.

## Terminal layer (K6t)

### tessera

The branch `inline-viewport-kitty-keyboard` of pyrlyn/tessera (commit a7a02e4, pinned in
`data/shared-builds.json` until it is merged) adds what the terminal layer needs:

- `InlineScreen`: a live region of a given height at the bottom of the main screen, placed from the cursor row the
  terminal reports, diffed frames, `insertAbove` that scrolls finished lines into the terminal's own scrollback
  (one scroll for a cell that fits above the region), and a resize that settles before the region is rebuilt, so
  no line is printed twice;
- the kitty keyboard protocol: `CSI u` decoding (with key releases and repeats), the flags pushed on start and
  popped on stop and from the exit hooks, and `TerminalReplyEvent` for answers to queries;
- `HeadlessTerminal` writing the same mode sequences a real terminal gets, so tests read the bytes.

### Ported

Common code, tested on the JVM and natively:

- `Caps`: the environment's guess (the archive's twelve-terminal table), `[tui.caps]` overrides by the config's
  names, and `CapsQuery`, which reads the answers to one probe (OSC 22 `?pointer`, `CSI ? u`, then `CSI c` as the
  backstop) into the two fields only the terminal can decide.
- `TerminalEscapes`: OSC 52 copy, OSC 9 and OSC 777 notifications with the BEL after them and every control
  character taken out of the text, OSC 9;4 progress, OSC 22 pointer shapes.
- The keymap: the archive's 35 `KEYMAP` rows, actions, the idle, running, modal and overlay contexts, rebinding
  from `~/.cox/keybindings.toml` over the actions Claude Code's `keybindings.json` shares with cox, and the
  conflicts `doctor` lists.
- Slash commands: the `COMMANDS` table (in `:protocol`, beside the `SlashCommand` it names), the parser for every
  command the archive's TUI handled itself, `!` and `!!` shell lines, `/help` and `/autocompact`'s line.
- The composer and vim keys over a text area that ports the parts of tui-textarea they rely on (undo runs, the
  yank buffer, word motions), so the archive's vim tables pass unchanged.

POSIX code, tested natively against `HeadlessTerminal`:

- `TuiLoop`: the inline region of `min(15, height - 2)` rows, a 20 ms poll, a channel of outside messages drained
  on every pass, the 100 ms tick, mouse capture only with `tui.mouse`, bracketed paste, focus reports and the kitty
  flags only where the capabilities say so, and the terminal put back (progress cleared, pointer reset, flags
  popped) however the loop ends. K6t drew a placeholder; K6c replaced it with the view.
- `CapsProbe`, the tessera key mapping and the reader of `keybindings.toml`.
- `BufferSnapshots`: the archive's two snapshot forms (`buffer_to_string` and ratatui's `Buffer` debug form)
  written from a tessera buffer. The test draws the archive's `ctx_share_dark` cells and gets the snapshot's bytes.
- The ledger: `ScreenLedger` in the tests lists all 107 snapshots, 27 deferred to K7, K8 and K10 with their reason
  and, after K6t, 80 not drawn yet; `ScreenLedgerTest` fails on a snapshot the ledger does not place or names twice.

### Differences from the archive

- The loop polls and drains a channel instead of selecting over input, events and the tick (above).
- The capability probe reads whole reply sequences from tessera's decoder, not raw bytes from the tty, and starts and
  stops the terminal itself before the loop starts it with the flags the answers allow.
- tessera has no BackTab key: Shift+Tab arrives as Tab with Shift, which the keymap takes as the same key. A key
  release is not a press; push-to-talk (K10) is the only thing that will want it.
- The keymap loader takes the TOML file's tree, since the kit's TOML reader has no JVM target; POSIX code reads the
  file. The plugin leader keys come with K7.
- `/refine`'s arguments are passed on unparsed until K8 brings it.
- The pointer effect names the CSS shape; the archive's `Pointer` enum comes with the view that hovers.
- tessera keeps a wide character's second cell empty and in the character's style; the snapshot writers print it
  as ratatui's reset cell, a space in the default style.

### Left for later slices

- K6c: the state and its update function, the view, `cox` without a prompt opening the loop with the config's
  `tui.mouse`, `tui.vim` and `[tui.caps]`, the keybinding files read from the home directory (done in K6c, below),
  OSC 8 around the links of a frame, and the `doctor` rows for the capabilities and keymap conflicts (still open).
- Drawing the 80 snapshots marked not drawn yet, slice by slice, until K6x removes that state.
- A wake-up from another thread in tessera, which would let the loop block instead of polling.

## State, cells and frame (K6c)

### tessera

tessera is pinned at 20122b2 of its `cox-k6` branch, which adds the card and panel widgets. The view draws through
them: `railCard` for the tool cards, `statusLine` for the status row (fitted by cell width), `banner` for the
security banner, `checklist` for the todo panel. The other cells are `:render` lines laid out on tessera's buffer.
No tessera change was made in this slice.

### Ported

Common code, tested on the JVM and natively:

- `State` and its fold of the session's events (`EventFold` and the files beside it: turns, items, tools, tasks,
  session events), the cells (`Cell`, `CellLines`, `ToolCard`), the running cell's ticks, the queue of messages typed
  while a turn runs, `Replay.seed` for `--resume` and `--continue`.
- `Update`: messages (keys, pastes, ticks, resizes, focus, the wheel, session events, git status, the diff, the
  status command's output) in, `Cmd`s out (submit, quit, clear, fork, handoff, copy, fetch, progress,
  notifications), so nothing in the state does I/O; key actions, the modal keys, `Ctrl+C` that
  interrupts a running turn and quits an idle one on the second press.
- The status line: its segments (model, mode, sandbox, context share, cost, git branch and counts, tasks, the
  scripted row), their priority, and `StatusSegment.fit` by cell width.
- The minimal modal, picker and act screens the frames need (approval, question, files, commands, history,
  sessions), their key handling and their lines; the full ones are later slices.
- `TuiSettings`: `[tui]` read into the state (`vim`, `theme`, `show_thinking`, `mouse`, `glyphs`, `icons`, `color`,
  `git`, `motion`, `caps`) through `:render`'s resolvers; what cannot be used is a notice.

POSIX code, tested natively:

- `View`, `Widgets` and `Paint`: the frame (cells above, the running cell, the composer, the status row) on tessera,
  with the theme, glyphs and colour depth from `:render`. `CoxApp` connects the state to `TuiLoop`.
- In `:cli` (POSIX): `cox` and `cox <prompt>` open the UI on a session opened as `cox run` opens one, with
  `--resume` and `--continue`. The session's events, `git status` every 2 s (`tui.git`) and `git diff` for `Ctrl+G`
  reach the state through the loop's channel, and the state's commands run off the loop thread, so session I/O
  stays outside the state. `/clear` closes the session and opens a fresh one; the keybinding files are read from
  the cox home and the user's home and fail open. Without a terminal on stdin and stdout, and on Windows, `cox`
  points at `cox run -p`.

### The ledger after K6c

| State | Snapshots |
|---|---|
| Drawn, same text | 28 |
| Corrected (below) | 22 |
| Deferred to K7, K8, K10 | 27 |
| Not drawn yet (modal, picker and overlay slices) | 30 |

The cell snapshots are drawn from the archive's own event stream: `mise run fixtures:import` copies it into
`fixtures/tui-events`, and the tests fold it into the state before drawing.

Decided by Ivan on 2026-12-04: the archive's status line fitted its segments by counting bytes, not cells, so with
multi-byte characters in the row it dropped segments that fit. K6c fits by cells and does not repeat that bug. The
ledger has a third placed state, `Corrected(test, reason)`, with the reason "the archive counted bytes, not cells;
decided by Ivan on 2026-12-04": the test asserts cox's own output and that it differs from the fixture only in the
status segments the bug dropped. The fixtures are not edited. `ScreenLedgerTest` counts a corrected snapshot as
placed. All 22 corrected snapshots differ only in the status row.

### Differences from the archive

- The status line fits by cells (above). `status_narrow_60` is exact anyway, since only the pinned segments are
  left either way.
- A status row wider than the terminal is cut without an ellipsis, as the terminal cut the archive's.
- The widget theme's `muted` style is the dim modifier only, as the archive dimmed, not a grey colour.
- Hint and help widths count columns, not bytes.
- A card wraps its body lines under the rail.
- No OSC 8 around links yet; the archive's `osc8` test is not ported.
- Highlighting is tree-sitter through an injected highlighter (see Highlighting above).
- The picker is a substring filter without nucleo's ranking, so the `@` mention and slash palette frames are not
  drawn yet.
- The context overlay is blank; the mouse only scrolls; there are no plugin or voice segments (K7, K10).
- `Replay.seed` keeps no turn marks, so a resumed session cannot rewind to a turn from before it was resumed.
- Only the built-in themes are read; theme files in `~/.cox/themes` come with the theme picker slice.
- The background is not queried with OSC 11; `tui.theme = "auto"` takes it as dark.
- The `status_line` command is not run; its row stays blank, as a command that printed nothing.
- Fork and handoff show a notice that points at `cox run --resume`; child sessions come with K8.

### Left for later slices

- The modal, picker and overlay slices: the 30 snapshots not drawn yet (approval and question modals with their
  diffs, the file, command, session and theme pickers with ranking, the diff view, rewind, the agents and context
  overlays, the theme editor) and user theme files.
- tessera changes worth proposing: a separator style or an ellipsis parameter for `statusLine`, a muted style for
  the spaces after a `railCard` rail, and a wake-up from another thread for `poll()`.

## Diff view and rewind (K6v)

### Ported

- The `Ctrl+G` view: `Ctrl+G` asks the runtime for `git diff HEAD` (K6c fetches it through the loop's channel), the
  answer opens the view, and a second `Ctrl+G`, `Esc` or `?` closes it. It draws through `:render`'s
  `diffViewLines`: a key line, then one headed block per file (`± path  +n −m`, the `index` and file lines, the
  hunks), or `no changes` for an empty or absent diff. The layout is the one the edit card uses: stacked below 120
  columns, two panes from 120 (`SIDE_MIN_WIDTH`, the archive's switch width), with the word diff of every replaced
  pair. `PageUp` and `PageDown` move 10 lines and the wheel 3, both kept between the first and the last line.
- The rewind timeline: `/rewind` and `Esc Esc` on an idle empty composer list the turns newest first as
  `T2 · 0 files · "prompt"` (the prompt on one line, cut at 48 characters), from the `TurnRow`s K6c folds from
  `TurnStarted`, the user message and `Checkpoint`. Picking a turn opens the what-to-restore picker (both, code,
  talk); its answer is the existing `Submission.Rewind(toTurn, code, conversation)`, and the core's `Rewound` cuts
  the transcript as K6c already did. The `/todo` panel goes back with it, to the last list written before the cut
  (the archive kept the list of the rewound turn). A busy session or one without turns gets a notice instead of an empty picker.
- The archive's `tests/it/diff.rs` and `tests/it/rewind.rs` (common, on the JVM and natively), and the three
  screenshots (native). `:render` needed nothing new: K6r had already ported the word diff and both layouts.

The ledger after K6v: 32 drawn, 26 corrected, 27 deferred, 22 not drawn yet. Four of the eight K6v snapshots are
exact; the two-file view, the 80-column view, the git diff screenshot and the rewind screenshot differ only in the
status row (`BYTES_NOT_CELLS`).

### Differences from the archive

- None in the view or the timeline themselves. Two K6c gaps their failing tests showed are fixed: the hint
  line advertised `Ctrl+E theme edit` over every modal (the archive only over the theme picker, which the theme
  picker slice brings back), and the wheel scrolled the view past its last line.
- The rewind rows are drawn by K6c's picker band (`▸` on the selected row); the picker slice's drawing replaces it.
- The archive opened the full-screen view only for `Ctrl+G`; a tool's patch is drawn in its card and in the approval
  modal through the same `diffLines`, so no second full-screen entry point was added.

### Left for later slices

- The picker's ranking and drawing (the picker slice), which the rewind pickers inherit.
- `Replay.seed` keeps no turn marks (K6c), so a resumed session's timeline lists only the turns since it was resumed.

## Modals (K6m)

The approval modal and the question modal, from the archive's `modal.rs` and its tests in `tests/it/approval.rs`
and `tests/it/question.rs`. No tessera change: the band is `:render` lines painted above the composer, like K6c's.

### Ported

Common code, tested on the JVM and natively:

- The approval modal (`ApprovalModal`, `ApprovalLines`): `y` or `Enter` allows once, `s` allows for the session,
  `n` or `Esc` denies with "denied by user", each sent as `Submission.Approve`. On a `bash` call `e` opens an edit
  line with the command; `Enter` sends the changed command as `Decision.Edit` with the input's other fields kept (an
  unchanged one is a plain allow), `Esc` leaves the line and the call still waits, `Backspace` removes a whole code
  point. The rows are the archive's: `approve <tool> <subject>?`, an `edit` call's proposed diff, the reason (rule,
  risk, sandbox denial or policy) and the keys.
- The proposed diff: an `edit` call's `old` and `new` become a unified diff through `:render`'s `proposedDiff` and
  print through `diffLines`, the edit card's renderer, even while `Ctrl+O` folds diffs. At most 12 rows show; the
  rest is a dim `… n more lines` row.
- The question modal (`QuestionModal`): a digit as the first key picks that option (`1` to `9`), any other
  character types a free-text answer that `Enter` sends, `Esc` dismisses with no answer so the call fails. The
  think-price question keeps its answer in the UI as before.
- An MCP server's elicitation reaches the modal as a question whose source is `mcp:<server>`: it reads `mcp`
  instead of `ask_user` and names the server first, in the agent colour.
- Prompts that queue up (`ModalQueue`): an approval or question that arrives while one is open waits in
  `State.waiting`, and each answer opens the next. `ApprovalDecided` closes only the prompt of its own call, open or
  waiting, so an interrupt (which the core reports as a denial of every waiting call) clears them all.

POSIX code, tested natively: the band takes the frame's width, so the diff is laid out for the columns it is drawn
in.

The ledger after K6m: 30 drawn, 27 corrected, 27 deferred, 23 not drawn yet. Of the seven modal snapshots,
`diff_two_files` and `question_modal_labels_mcp_server` are drawn; the two approval frames, the question frame and
the two whole-screen shots are corrected, and differ from the archive only in the status row (`BYTES_NOT_CELLS`).

### Differences from the archive

- Several prompts wait in turn. The archive had one slot for them: a second approval or question replaced the
  first, whose call then waited for an answer nobody could give, and any `ApprovalDecided` closed whatever approval
  was open, the next one included.
- `PageDown` and `PageUp` scroll a proposed diff longer than 12 rows, with a dim `… n lines above` row once scrolled.
  The archive only folded the rest, so the user approved an edit whose end they could not see.
- The edit line, the typed answer, the rule and the reason's detail pass the sanitizer like every other drawn string.
- The `Ctrl+E theme edit` hint is left out of every modal's composer hints (the archive's T46.7); K6c's hints
  showed it over the approval and the question. The theme picker slice shows it over `/theme` again.

### Left for later slices

- The subagent's name on a relayed approval or question (`approval_modal_shows_source_agent`,
  `ask_user_surface_shows_which_agent_is_asking`): drawn by the same `askedBy` row, deferred to K8 with subagents.
- The plugin grant and removal dialogs: K7. `ask` and `askNext` are where a K7 grant joins the same queue.
- Wiring an MCP server's elicitation from `:mcp` into the session's `QuestionAsked` with an `mcp:<server>` source;
  the modal is ready for it.

## Overlays, agents and themes (K6o)

### Ported

Common code, tested on the JVM and natively:

- `/agents` (`Agents`): one row per sibling session (`Presence`, which the runtime hands in with `Msg.Agents`) and
  one per background task the session's events started, as the archive's narrow card: name, preset, tier, cost,
  elapsed and state. `Up` and `Down` move, `Enter` on a sibling asks for its rollout (`Ask.Rollout`) and keeps the
  list until `Msg.Rollout` answers; the rollout goes through `Replay.cells`, the one cell renderer, into the
  read-only `Modal.Transcript`, which pages from its top. With nothing to list it is the old notice. The status line
  counts the siblings after the mode, with `!` while one waits for its user.
- `/context` (`contextLines`): the window, the share in use and one bar split into system, tools, instructions and
  history with a fill character per part, then the legend and the cached count. The split is the core's `:tokens`
  estimate from `Event.ContextBreakdown`; the parts are rescaled to `Status.contextUsed`, the provider's count once
  a call reported one. Before the first request it says so; with no window it says the window is unknown.
- The theme editor (`ThemeEditor`, `Modal.EditTheme`): the 17 tokens of one theme with a swatch and the value, the
  selected one edited in place, ten rows at a time. Every input that parses is drawn at once; `Esc` puts back what was
  drawn when it opened; `Enter` or `Ctrl+S` asks the runtime to save (`Ask.SaveTheme`), under `<name>-custom` for a
  built-in, and `Msg.ThemeSaved` puts the file into the catalog and draws it. `openThemeEditor` opens it by name with
  the theme to restore, for the theme picker's `Ctrl+E`.
- `TuiSettings.apply` takes the theme catalog and sets the state's catalog and background.

Native code:

- `:render`: `readThemeCatalog` names every theme file it left out, and `saveThemeFile` writes
  `<themes>/<stem>.toml` through `setToken`, from the file already there or the built-in a `-custom` name was made
  from, replaced whole through the kit's `fs`. Only a plain lowercase file name is written, as the archive checked.
- `:cli` reads `<home>/themes` once when the UI starts: a broken file is a notice and is skipped. The editor's save
  runs off the loop's thread, then sets `tui.theme` in the user's config; a refused name, a failed write or a config
  that cannot take the name is a warning, never fatal. The tests write only under a scratch home.

The slice draws eight snapshots: five exactly (the agents list, its rows, the rollout, the editor in Unicode and
ASCII) and the three context overlays corrected. On this branch the ledger stands at 33 drawn, 25 corrected, 27
deferred and 22 not drawn yet.

### Differences from the archive

- A theme file that does not parse is warned about; the archive left it out silently.
- The context overlays differ from their snapshots only in the status row, which keeps the sandbox segment the
  archive's byte count dropped (`Corrected`, as in K6c).
- The composer's hints lay their dim style under the whole row, as the archive's line widget did; K6c had drawn it
  under the text only, which only a `Buffer` debug snapshot shows.
- The editor's save and the config write are one runtime step, so the state needs no command to persist `tui.theme`.
- `PresenceStatus` and `Presence` lived in `:tui` until K6s moved them into `:protocol`, where the archive had them.

### Left for later slices

- ~~Nothing lists the sibling sessions yet~~: done in K6s ([[#Presence (K6s)|Presence]]); the runtime sends
  `Msg.Agents` and answers `Ask.Rollout`.
- The theme picker's `Ctrl+E` that opens the editor on its row, and `/theme` choosing a theme: done by the picker
  slice and the exit check.
- K8: the worktree marker and the last-message line on an agent's card.

## Pickers (K6p)

### Ported

- `picker.rs` except the `/plugin new` language list (K7), `@agent` rows (K8) and the rewind rows (the diff view
  slice): the kinds `@`, `/`, `Ctrl+R`, `/resume`, `Tab` on a `git` line and `/theme`, at most eight rows, the keys
  (`Esc`; `Backspace` past the query closes; `Up` and `Down`; `Enter` or `Tab` chooses; a character without `Ctrl`
  types), the rows and their drawing, `treePrefix`, `sessionEntry` and `projectHeader`. Its tests are ported, with
  the archive's picker flows (`@` with `Tab`, the `/` palette, `Tab` on a mention, the shell completion tests) and
  the `/theme` picker tests that do not need the editor.
- The rank: nucleo with the path config, smart case, the query split into atoms, best score first and equal scores
  in UTF-8 order. `:search` already had nucleo's scorer for `glob` (`FuzzyQuery`), so the picker ranks through it
  (`rankRows`) rather than through tessera's `FuzzyMatch`, which is a different algorithm (prefix, then substring,
  then subsequence bands, with ties in input order). The comparator is `Utf8Order`, moved from `:sandbox` to
  `:glob`, where the glob matcher already had its own copy for class ranges.
- `/theme`: the catalog's names (the built-ins, then `<cox home>/themes/*.toml`, read by `:render`'s
  `themeCatalog`), every move previews the row, `Esc` puts back what was drawn, `Enter` keeps the row through
  `Cmd.PersistConfig`, which `:cli` writes as `cox config set` does. `/theme <name>` applies and keeps a listed name.
  `Ctrl+E` is taken over `/theme` only, and only its hint row offers it.
- In `:cli`, as the archive did when a session opens: the `@` rows (`workspaceFiles` in `:tools`, the walk `glob`
  takes through the confined file access, relative and sorted), the branches `git for-each-ref` lists, this
  project's sessions (the store's tree under the git root, with the project's totals as the header row) and the
  theme catalog. `cox sessions` now uses `:tui`'s `treePrefix` instead of its own copy.
- The ledger: `PickerScreensTest` draws four picker snapshots exactly and three corrected (below). On this branch
  that leaves 32 drawn, 25 corrected, 27 deferred and 23 not drawn yet.

### Differences from the archive

- The scorer is `:search`'s port of nucleo: letters with diacritics are not folded to their base letter (nucleo's
  `Normalization::Smart` was on), and a grapheme cluster is approximated as `:search` describes. Every archive
  picker test and snapshot ranks the same.
- The three whole-screen shots (`file_picker_on_at_mention`, `slash_command_palette`,
  `theme_picker_over_the_built_ins`) are corrected for the status row the archive fitted by bytes; the other four
  are drawn exactly.
- `syntax: ` rows apply only the two highlighting themes `:render` has, since `.tmTheme` files are not read (K6r),
  so the runtime offers no such row.
- The query row is sanitized like the rows.
- `Ctrl+E` over `/theme` said the editor was not built yet until the exit check wired it (below).

### Left for later slices

- Done in K6x: `Ctrl+E` on `/theme` calls the theme editor with `themePrev` as what to restore, and a saved theme
  joins `themeRows` before the `syntax: ` rows; `State.themes` and `State.dark` are one set of fields.
- `@agent` rows tagged `agent` (K8) and the `/plugin new` language picker (K7).
- `Ctrl+R`'s rows from other sessions are still not read by `:cli`.

## Presence (K6s)

The rest of archive P27, "Agents you can see": the presence records (archive `cox-ext/src/presence.rs`, plan A14),
so `/agents` lists the other sessions of the workspace and opens their rollouts.

### Ported

- `cox.protocol.Presence` and `PresenceStatus`, moved out of `:tui` with every field of the archive's record. The JSON
  is serde's byte for byte (field order, no spaces, no `worktree` when it is absent, unknown fields skipped), held by
  `PresenceWireTest` against the archive's own bytes.
- `:session` writes one record per session under `<cox home>/presence/<id>.json` (`PresenceWriter`): idle when the
  session opens, then active with the turn counted on each turn, active on each tool call, waiting on an approval,
  idle when the turn is done; the paths of successful `edit` and `write` calls, newest last, twelve at most. Each
  change is a heartbeat; `Opened.close` takes the record away. A record is replaced whole through the kit's `fs`, and
  a failed write is dropped, never fatal.
- `Presences.others`: the other sessions of the project, newest heartbeat first, a record silent for ten minutes read
  as stopped, one silent for a day deleted, one that does not parse skipped. `Opened.siblings()` asks it for the
  session's own project; `Opened.rolloutOf` reads a sibling's rollout from the session's store, empty when it cannot.
- The project identity: `:config`'s `findMainCheckout` gives the main checkout a linked worktree shares, and `:cli`
  puts it in `Places.project`; without one the git root, then the folder, as the archive fell back.
- `:cli`: the terminal UI polls the siblings every two seconds on the IO dispatcher, as its git poll runs, and sends
  `Msg.Agents`; `Ask.Rollout` is answered with `Msg.Rollout` off the loop's thread. The write goes through the session
  assembly, so `cox run -p` and `cox acp` show up as the UI does.

The archive's tests are ported: `PresencesTest` (others, stale, sweep), `PresenceWriterTest` (the hook test's status,
turn and edited paths, the end), and on top `PresenceSessionTest` (the assembled session), `HostPresenceFilesTest`,
`MainCheckoutTest`, `PresenceRunTest` (`cox run -p` leaves no record behind) and a `TuiRunTest` case where a sibling's
record in the home is counted on the status line. No snapshot changes: the overlay was drawn in K6o.

### Differences from the archive

- The record follows the session's events, not the hook seam. `:protocol` has the `Hook` interface, but the loop does
  not call it until K7, so the writer watches the store the session writes every event through (`Watched`, a
  decorator `openSession` hands the core). Every surface still writes it, and a subagent's events, which go to its own
  rollout, do not move the parent's record.
- A session writes its record when it opens, idle on turn 0; the archive wrote it at the first prompt, so a session
  that had not been prompted yet was invisible.
- An answered approval sets the record back to active; the archive kept it waiting until the approved call ended.
- The project identity reads `.git` and `commondir` instead of running `git rev-parse --git-common-dir`. A clone and a
  linked worktree give the same answer; a submodule or a separate git folder is its own project, where the archive
  took the parent of its git folder (`.git/modules` for every submodule of a repository).

### Left for later slices

- K7: the hook that adds the others to each prompt as context (the archive's `describe` and `with_context` on
  `UserPromptSubmit`), once the loop calls `Hook`; the writer may then move onto the hook seam.
- K8 worktrees: `--worktree` filling `Presence.worktree`, and the warning when another live session holds the same
  worktree (the archive's `holder`).

## Terminal extras (K6e)

These close the K6c gaps that are not screens; the K6c differences about OSC 8, OSC 11, turn marks, the
`status_line` command and fork and handoff no longer hold. No tessera change was made: tessera's `Hyperlinks`
already carries OSC 8 for `InlineScreen.draw` and `insertAbove`.

### Ported

- Turn marks: `:core` keeps a public `TurnMark` per main turn (its number, where it starts in the history, the files
  its checkpoint holds) and `Session.turnMarks()`. `Replay.seed` takes them, so a resumed session lists its turns
  and `/fork N` and `/rewind` reach turns from before the resume.
- OSC 11: with `tui.theme = "auto"` and outside tmux, the start-up probe asks for the background before its device
  attributes backstop, in the same round trip and within the archive's 100 ms. Dark or light comes from the reply,
  dark without one. The syntax theme follows the resolved background. The terminal is injected, so tests never
  touch a tty.
- OSC 8: `Paint` records the links of the spans it draws (`:render`'s marked and linked spans, and the subject of a
  file tool's card), and `FrameLinks` resolves them into tessera's `Hyperlinks` for the frame and for each finished
  cell printed into the scrollback. The gate is the archive's: `Caps.osc8` (the terminals the archive listed) or
  `[tui.caps] osc8`. A target outside the workspace, or a link cut by the right edge, stays plain; without OSC 8 a
  link that hides its target is underlined. The archive's `osc8` test is ported.
- `tui.status_line`: `/bin/sh -c <command>` under the session's sandbox, read-only and offline unless the session
  is danger-full-access, and never bare: a host that cannot wrap it gets one warning, `tui.status_line is off: …`,
  and no row. Its stdin is the status JSON under Claude Code's field names plus `session_id`, `cwd`, `workspace` and
  `version`; it sees only `CHILD_ENV_ALLOWLIST` and `COLUMNS` and runs in the first workspace root. stdout is capped
  at 4 KiB, stderr is dropped, `timeout_ms` kills it, and the first line is sanitized and trimmed; a failure blanks
  the row. A 300 ms debounce, a newer input that kills the run in flight, and `refresh_s` re-runs, as the archive's
  runner did. It runs off the loop thread through pyrlyn-kit `process` (`spawnPipes`). The archive's tests are ported.
- `cox doctor`: the terminal row adds the size, what `theme = "auto"` resolves to and whether OSC 11 answered, each
  capability with what decided it (`config`, `query` or `env`) and how notifications are written; a `keybindings`
  row warns about skipped bindings and keys two actions claim. The terminal it asks is injected through `Devices`.
  Windows keeps only the `TERM` row.
- Fork and handoff: `:session`'s `SessionSpec.origin` is `Origin.Resume`, `Origin.Fork` or `Origin.Handoff`; a
  child is built with `:core`'s `Session.child` and `Lineage`, the parent's rollout is only read, and the child's row
  names its parent. `/fork [N]` and `/handoff <objective>` leave the loop; the parent is closed, the child opened and
  replayed with the archive's announcement (`fork at T2: session …, child of …`). A child that cannot be opened
  leaves the user in the parent, resumed, with `… failed: …; still in …`.

### Differences from the archive

- A handoff carries no summary: there is no summariser before compaction (K8), so the child says "(no summary: the
  summariser returned nothing)", the archive's own text for an empty summary.
- On a Linux host whose only sandbox is Landlock the status line does not run (one warning): a child started
  through pyrlyn-kit `process` cannot apply Landlock between fork and exec, which the archive did.
- The newest status input replaces one still waiting; the archive dropped the newer one when its queue of four was
  full.
- stdout past the 4 KiB cap is read and dropped, so a command that prints more and exits 0 still shows its first
  line; the archive stopped reading, and such a command blocked until its timeout.
- The OSC 11 query rides the capability probe instead of being a query of its own.

### Left for later slices

- The handoff summary, with compaction (K8).
- The status line on Landlock hosts, once a child started through `process` can be confined there.
- The plugin OSC 8 snapshots stay with K7. This slice draws no snapshot: the ledger stays at 28 drawn, 22
  corrected, 27 deferred and 30 not drawn yet.

## Plain surface and pointer (K6l)

### Ported

- The archive's `plain.rs` (T29.1) in `:cli` common code over an injected console and keyboard, so it runs on every
  native target, mingw included, and in a pipe. `--plain`, `tui.screen_reader` or `COX_PLAIN=1` runs it in place of
  the terminal UI, on a session opened as `cox run` and the UI open one (the line's first prompt, `--resume`,
  `--continue`). It prints labelled lines only (`you:`, `cox:`, `thinking:` with `show_thinking = "full"`, `tool:`,
  `result:`, `notice:`, `warning:`, `error:`, `cost:`, `status:`), never moves the cursor, rings BEL before each
  prompt, and brings a prompt back below any line printed under it.
- Approvals read `1` allow, `2` allow for the session, `3` deny; a question lists numbered options and takes a
  number or free text, an empty line dismisses it. Prompts that arrive together wait in turn.
- Markdown tables read as `Header: value; Header: value` rows; a tool result shows its line count, its first and
  last three lines and, when shortened, `cox expand <id>`. A turn ends with its cost and tokens and the status row as
  text (`StatusLine.text`, folding only the events the row shows).
- Slash commands are read as typed text: one that submits or sets the permission mode runs, `/help`, `/cost` and
  `/quit` answer in place, and any other says it needs the full TUI. Ctrl+C interrupts a busy turn, and
  twice at an idle prompt quits; the end of standard input denies what waits and ends cox. `COX_AX_STARTUP_QUIET_MS`
  waits before the first prompt.
- In the terminal's line mode Ctrl+C is SIGINT: a cinterop handler (`interrupts.def`, `sigaction` with `SA_RESTART`
  on POSIX, `signal` on Windows) only counts presses, since a signal handler may not run Kotlin, and
  `SystemKeyboard` polls the count. A typed line is echoed by the terminal; read from a pipe, cox prints it.
- The archive's unit tests and its PTY transcript (`it__plain__plain_transcript.snap`, imported by
  `scripts/archive_fixtures.py` into `fixtures/plain/`), which a scripted terminal drives through the command line.
- T5.9: the pointer follows the cell under the mouse. tessera delivers motion (`MouseMode.Motion`, `MouseAction.Move`),
  so no tessera change was needed. The view records which rows hold a card and which hold text on every draw
  (`HoverRows`); a move maps the row through `:render`'s `Pointer.of(Interaction)` and writes OSC 22 only when the
  shape changes. A click on a card folds or unfolds it (the archive's T22.9), which is what makes a card `clickable`.

### Differences from the archive

- Ctrl+C during a turn interrupts it and drops the waiting prompts without sending a deny for each: the core's
  interrupt already ends the calls they belong to.
- The status row follows every event the TUI's status row follows, model switches and the context breakdown
  included; every event passes through `scrubEvent` first, as in `cox run`; MCP servers that did not start are
  printed as `warning:` lines.
- The pointer is moved only where the terminal answered the OSC 22 probe (`caps.osc22`); while a modal is open a
  card is not clickable.
- The transcript test masks token counts as the archive did and also treats any run of masked digits as one, since
  cox's tool schemas and system prompt are not the archive's.
- Two bugs found on the way are fixed with tests: `ask_user` got the headless fixed answer in the TUI too, so every
  question failed (surfaces now ask the person, through `StandIns.asks`), and the TUI's status row ignored
  `[budget]`.

### Left for later slices

- Nothing of T29.1 or T5.9.

## Exit check (K6x)

K6x merges the four screen slices (K6v [#148](https://github.com/pyrlyn/cox/pull/148), K6m
[#149](https://github.com/pyrlyn/cox/pull/149), K6o [#150](https://github.com/pyrlyn/cox/pull/150), K6p
[#151](https://github.com/pyrlyn/cox/pull/151)) into one tree over K6c and closes the ledger: the not-drawn-yet state
is gone, and `ScreenLedgerTest` fails for any snapshot that is not drawn, corrected or deferred. The presence records
(K6s, [#153](https://github.com/pyrlyn/cox/pull/153)), the terminal extras (K6e,
[#154](https://github.com/pyrlyn/cox/pull/154)) and the plain surface with the pointer shape (K6l,
[#155](https://github.com/pyrlyn/cox/pull/155)) joined after; none changes a screen snapshot, so OSC 8 and OSC 11
leave the plain-text frames as they were.

### The ledger

| State | Snapshots |
|---|---|
| Drawn, same text | 58 |
| Corrected (`BYTES_NOT_CELLS`, only the status row differs) | 38 |
| Corrected (`OSC8_AT_FLUSH`, OSC 8 around the run instead of inside a cell) | 1 |
| Deferred | 10 |
| Total | 107 |

Drawn and corrected by slice: K6c 28 and 22, K6v 4 and 4, K6m 2 and 5, K6o 5 and 3, K6p 4 and 3. K7d draws five of
the K7 snapshots, the plugin widget renderer's ([[k7-extensions|k7-extensions.md]]); its third part draws ten more
and corrects one (the plugin UI contributions and plugin management). `linked_span_with_osc8` is corrected too:
tessera writes OSC 8 around the run when it flushes, not inside the first cell as the archive did, and Ivan decided
on 2026-12-05 that this counts as corrected (`OSC8_AT_FLUSH`).

| Deferred to | Snapshots | Reason |
|---|---|---|
| K8 | 9 | subagents (5), architect and editor modes (2), `/refine` (1), worktrees (1) |
| K10 | 1 | voice |

### What the merge joined

- `Ctrl+E` over `/theme` opens K6o's theme editor on the selected row, with the screen from before `/theme` to put
  back (`themePrev`, the colours and the highlighting both); a syntax row stays in the picker. A theme the editor
  saves under a new name becomes a `/theme` row after the colour themes and before the `syntax: ` rows, as in the
  archive.
- The theme-edit hint fix, made three times, is K6p's rule: the hint shows only over `/theme`.
- `State` has one `themes` and one `dark`; the catalog is read once, by K6o's reader, which warns about a broken
  file. The editor's save and a `/theme` choice write the user's config through one `TuiFetch.configSet`.
- With K6e: the TUI's session loop seeds the history with its turn marks, then fills the pickers' rows, polls git
  and the sibling sessions, and runs the status line; a command goes to the status-line runner, leaves the loop for
  `/clear`, `/fork` or `/handoff`, or reaches `TuiFetch`. The theme catalog and the OSC 11 answer both feed
  `TuiSettings.apply`.
- With K6l: every session the TUI opens, a `/fork` or `/handoff` child and the parent it falls back to included,
  asks the person at it `ask_user`'s questions (`asks = true`); the views copy the frame's links and record the
  foldable cards' rows for the pointer; `Cmd.Pointer` sits next to the commands that leave the loop. `:cli`'s
  `RunPlace.open` takes one `Origin` (resume, fork or handoff) in place of a session to resume and a child, and
  `Devices` reaches the terminal through `TerminalDevices` (`doctor`'s probe and the plain surface's keyboard), which
  keeps both within detekt's parameter limits.

### Gates

`mise exec -- ./gradlew check ktlint detekt checkToolchainPins checkSourcesTracked checkModuleGraph --console=plain`:
`BUILD SUCCESSFUL` after the K6l merge, every test passing: 1464 on the JVM and 1872 natively (macosArm64), of
them `:tui` 170 and 277, `:cli` 46 and 151, `:session` 53 and 55. `mise run fixtures:check` and
`mise run scripts:test` (94 tests) pass.

### Not done in K6

- The status line on a Linux host whose only sandbox is Landlock, and the handoff summary, which comes with
  compaction in K8 (see Terminal extras).
- The Windows terminal is a tessera gap (the plain surface runs there); the event fold shared with the app Timeline is
  K10's.

## Highlighting

The archive highlighted fenced code, file output and diffs with syntect and two-face's Sublime grammars. cox already
compiles tree-sitter grammars into `:syntax` (for `read` outlines and the shell risk classifier), so highlighting
runs on tree-sitter highlight queries there, vendored by `scripts/grammars.py` like the grammars themselves.
`:syntax` returns capture names (`keyword`, `string.escape`) and `:render` colours them; `:render` depends on
`:syntax` for the grammar names and the engine interface, and on the JVM test bed its tests run with a scripted
highlighter. A language without a grammar is printed plain, as the archive printed a language syntect did not know.
The Dockerfile grammar, which a snapshot uses, is added; adding more is a binary-size choice.

## `:render` (K6r)

### Ported

Every module of `crates/cox-render` except `svg.rs`, with its tests (on the JVM, and on the native targets for theme
files and the real grammars):

- Themes: the 17 tokens, the ANSI-16 dark and light defaults, mono, truecolor overlays, theme files
  (`variant`, `syntax`, `[tokens]` with `dark` and `light`), the five built-ins, the catalog, `tui.theme`
  resolution, and the comment-keeping `set_token` on `toml-aot`, the TOML editor `:config` uses. The built-ins are
  copied from the archive by `scripts/archive_fixtures.py` into `data/themes/` with JSON twins and compiled in, so
  the JVM reads them too; user files are read and edited on the native targets, where the kit's TOML runs.
- Glyphs (`tui.glyphs`, the locale check, `[tui.icons]` sanitized and held to two columns), colour depth
  (`tui.color`, `NO_COLOR`, `COLORTERM`, `TERM`, the cube and the nearest ANSI colour), and the OSC 11 reply parse
  and luminance threshold.
- The styled document and markdown: `org.jetbrains:markdown`'s GFM tree is walked into the event stream
  pulldown-cmark gave the archive, so the renderer keeps its rules: headings, nested and numbered lists, task
  markers, quotes and lists inside them, fences (an open one while streaming too), indented code, aligned tables
  and the `Header: value` records past the width, rules, links that show their URL. The doc's own markdown writer.
- The diff model (hunk numbering, highlighting with the light colour beside the dark, the run pairing, the word diff
  capped at 400 characters, `revert_hunk`), the diff lines (`± path +n −m`, collapsed and expanded, side by side
  from 120 columns, stacked below, `fit`, the `Ctrl+G` view), the diff counts, link marks and their targets, the
  pointer shapes, and `Look`. The archive's `cells::wrap` lives here too, since every surface wraps the same lines.
- The unified diff engine of `:tools` moved into `:patch` (`lineHunks`), so a tool's diff, Review's diff and a hunk
  revert cut the same hunks.

### Differences

- Output types are `:render`'s own (`Color`, `Style`, `Span`, `Line`), shaped like ratatui's so `:tui` maps them
  one to one; text width comes from a `DisplayWidth` the caller passes, since tessera's is not on the JVM.
- Highlighting is tree-sitter, not syntect: capture names map onto base16-ocean's slots in its dark and light
  variants, so colours match the archive where the grammars agree on what a token is, not everywhere. `.tmTheme`
  files are not read and the syntax theme is one of the two ocean variants; a theme file naming another falls back
  to the one for the background. JavaScript is read by the TSX grammar. A highlighted line has no trailing empty
  run.
- A link mark carries its target (`Link.To`) instead of the archive's interned underline-colour id; the terminal
  layer still decides between OSC 8 and an underline. Paths are linked as POSIX paths only.
- A word range counts UTF-16 units, not UTF-8 bytes.
- An HTML block is a paragraph with one line per source line, never a run that holds a line break.
- `set_token` refuses a `tokens` written as one inline table (the archive edited it); the theme catalog lists user
  files by name, not in directory order.

### Left for later slices

- OSC 8 rewriting of marked cells, colour-depth mapping of a drawn buffer, and the OSC 11 query itself: `:tui`
  (K6t, K6c), which owns the terminal.
- Using `wrap`, the diff lines and the markdown lines in cells, and the theme editor that calls `setToken`: K6c and
  K6d.
- `svg.rs` (screen captures as SVG): not needed by any K6 snapshot.

## Terminal features tessera does not have yet

| Feature | Where it lives for now |
|---|---|
| Inline viewport | a tessera change (above) |
| Kitty keyboard protocol (tells `Ctrl+Enter` from `Enter`) | a tessera change: its `InputDecoder` has no `CSI u` |
| OSC 8 links | tessera's cells have no link; `:tui` writes OSC 8 around the marked ranges when it prints a frame |
| OSC 52, OSC 9 and 777, OSC 9;4, OSC 22 | raw writes through tessera's `Terminal.write`, in `:tui` |
| Windows terminal | tessera has no `mingwX64` target |
| Screen reader | the plain surface (`--plain`), as in the archive, not the TUI (K6l) |
