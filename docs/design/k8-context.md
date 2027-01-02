---
title: "K8: context economy"
tags:
  - cox
  - spec
---

# K8: context economy

Status: **started**. What a tool result costs a request is limited: a long result is cut, a JSON dump is folded, a
repeated read becomes a pointer, an old result becomes a marker. Near the limit of the window the old turns become a
summary. The rest of the milestone is listed under [[#Left in K8|Left in K8]].

The exit check in [plan.md](../plan.md) is a bench table with measured numbers; it is under [[#Measured|Measured]].
Tracking issue: [#111](https://github.com/pyrlyn/cox/issues/111).

## The rule

**Nothing is lost** from the rollout and the archive. The loop archives every tool output whole before anything shortens it, and what stands in its
place names the archive row, so `expand` (which asks nobody for approval) shows the rest. A result that could not be
archived is never shortened.

The cut and the pointer happen once, when the result is recorded. The event log, the history, a resumed session and
every surface hold the same text. Old results are replaced later and in the request only, in steps that are rare on
purpose: each one makes the provider read the conversation uncached once.

## The cut

`VisibleText` in `:core`, the archive's `truncate.rs`. A result of more than `context.tool_output_visible_bytes`
keeps its first `tool_output_head_lines` and last `tool_output_tail_lines` lines around a marker:

```
[… 42 KiB archived; expand #01ARZ3NDEKTSV4RRFFQ69G5FAV lines 61–980]
```

When that is still too long, lines go from the tail first, then from the head.

Output of `bash` is folded first: three or more lines in a row that differ only in their digits become the first one
and a count (`Compiling 1/9 (×9)`). A line with `error`, `failed`, `panicked` or `warning:` folds only with its exact
repeats, because its digits are what tells two diagnostics apart.

## Folded JSON

`JsonFold` in `:core`, the archive's `json_tree.rs`. A JSON dump on one line has no lines the cut could keep, so it
becomes one line per object first. A value that repeats is written once under `VARS`, a set of fields that repeats once
under `ELEMENTS`:

```
VARS
v1 {"color":"red","opacity":1}
ELEMENTS
e1 fill=v1 visible=true
[ROW] "Title" #r1 template=e1
[ROW] "Body" #r2 template=e1
[… 42 KiB archived; JSON folded; expand #01ARZ3NDEKTSV4RRFFQ69G5FAV]
```

- **Lines.** The objects of the root array, and below them those of `children`, indented. `type`, `name` and `id` have a
  place of their own in the line. Every node keeps its line, also when all of it repeats.
- **Nothing is dropped.** Numbers keep their digits, and a string that could be read as a number, a literal, `v1` or
  `e1` is quoted. Only the cut, which runs on these lines, leaves something out.
- **What stays JSON.** A value whose fold with the marker is not shorter; a table, that is an array of objects with the
  same three or more scalar fields; an object that holds its list under another key than `children`, unless its values
  repeat enough; nesting deeper than 128 levels.
- **Which tools.** All but `read`, `grep` and `expand`: an edit has to match what the first two showed, and `expand` is
  how the raw text is reached.

## Repeated reads

`Dedup` in `:core`, the archive's `dedup.rs`. The same read-only call with the same output within
`context.dedup_window_turns` provider calls is answered with a pointer:

```
unchanged since turn 3, see #01ARZ3NDEKTSV4RRFFQ69G5FAV (expand to re-show)
```

- The output decides, by its SHA-256: a file another process changed is shown again.
- A write forgets the reads whose subject is a prefix of its own or the other way round. A command forgets all.
- A failed call, `expand`, and an output no longer than the pointer are never replaced.
- A rewind of the conversation forgets all: the result a pointer would name is no longer in it.
- The table lasts as long as the process, so a resumed session shows a read once more.

## Old results

`Microcompact` in `:core`, the archive's `context::microcompact`. In a request, the results of old turns are replaced by
a marker; no model is asked, and the history and the rollout keep the text:

```
[old result cleared; 42 KiB archived; expand #01ARZ3NDEKTSV4RRFFQ69G5FAV]
```

- **What is old.** A result stays whole for `context.microcompact_after_turns` turns (6), its own included, and for
  `context.keep_turns` (2) if that is more. The running turn is never touched.
- **When it is replaced.** At the start of a turn, if the results that grew old since the last clearing free at least
  half as much text as the conversation then holds. Until then they wait, and then they go together.
- **What stays.** A result that is not archived, and one no longer than its marker. An image a tool returned stays too,
  because its bytes are not in the archive.

Why not turn by turn, as the archive did: a changed message near the start moves everything after it out of the
provider's cached prefix, so one old turn per turn means no cache hit on the conversation at any turn's first call. With
turns of equal size and the default window, results now go three turns at a time. Thinking and images are not weighed.

Anthropic charges 1.25 times the input price to write the cache and 0.1 times to read it, so a step that frees half of
what is left pays for itself after about 23 provider calls, and sooner when the cache had expired anyway.
[[#Measured|The bench]] tried other parts than the half.

Which turns are cleared is computed from the messages alone, by playing the session forward turn by turn. No state is
kept and no event is written, so a resumed session sends what the live one did. A clearing also empties the table of
repeated reads: a pointer should not send the model to a result the request no longer carries.

## Compaction

`Compaction` and `Summariser` in `:core`, the archive's `compact.rs`. One summary takes the place of every turn but the
last `context.keep_turns` (2, never fewer than the running one).

**When.** Before a provider call whose estimated request is over `context.compact_at` (0.75) of the model's window, also
in the middle of a turn; and on `/compact [focus]` between turns. The estimate counts the request as it is sent, after
old results were replaced. A request that is still over the limit afterwards is sent, and the provider decides.

**How.** The `PreCompact` hook may block it. The model of the `compact` job (`cheap` by default) gets the old turns as
plain text and writes the summary under fixed headings. The call is a row in the usage ledger and counts against the
budget. Then three events follow: the summary's `ItemStarted` and `ItemDone`, and `Compacted` with the prompts of the
turns that went. `PostCompact` runs last.

**It only appends.** The rollout keeps every event. The fold of `Compacted` in `History` drops the turns and puts the
summary first, for the live session and for a resumed one alike. The turns that stay keep their numbers, so `/rewind`
still finds them. A rewind to a turn that was compacted away leaves the summary, which may speak of that turn.

**When the small model's window is too short** it is asked again with each tool call and result cut to 200 characters
at either end, then with the middle of the whole transcript left out.

**When it fails** (no answer, or under 500 characters, which would throw the session's memory away for nothing) a notice
says why and the conversation stays. The turn goes on without a second try; the next turn tries again.

## Measured

`mise run bench:context` replays written sessions through the real loop with the real tools and the default config,
once as shipped and once per mechanism without it (the repo map: with it). No model and no network; every run gives the same numbers.

- **Sessions.** The archive's five (`fixtures/token`, six turns each) over its small workspace with one file of 64 KB,
  and one of six turns whose tool answers with a page of a design as JSON on one line. They were written to use the
  mechanisms, so the shares are near the most to expect and no average of real work.
- **Input.** The sum over all provider calls of the estimated size of the request (`:tokens`, bytes and schema keys).
- **At cache prices.** The same input with 0.1 for the part that starts like the request before it and 1.25 for the
  rest, which is what Anthropic charges when the cache never expires. It is computed from the requests, not billed.
- **Not measured.** How well a model works with the shorter text, and what it costs when it asks for the rest with
  `expand`: the script never does.

One session of 36 turns, 72 calls:

| Mechanism | Input without it | Input with it | Saved | Saved at cache prices |
|---|---|---|---|---|
| cut of long results | 699398 | 503106 | 28.1 % | 40.7 % |
| folded JSON | 583793 | 503106 | 13.8 % | 22.4 % |
| repeated reads | 528599 | 503106 | 4.8 % | 11.4 % |
| outlines | 479702 | 503106 | -4.9 % | -3.8 % |
| deferred tools | 559835 | 503106 | 10.1 % | 7.5 % |
| old results | 643212 | 503106 | 21.8 % | 9.8 % |
| repo map (1000 tokens) | 503106 | 579481 | -15.2 % | -10.9 % |
| compaction | 503106 | 480799 | 4.4 % | -18.8 % |

The same turns as six sessions, 72 calls:

| Mechanism | Input without it | Input with it | Saved | Saved at cache prices |
|---|---|---|---|---|
| cut of long results | 542662 | 390287 | 28.1 % | 29.8 % |
| folded JSON | 470975 | 390287 | 17.1 % | 21.4 % |
| repeated reads | 399230 | 390287 | 2.2 % | 4.1 % |
| outlines | 391747 | 390287 | 0.4 % | -0.3 % |
| deferred tools | 447016 | 390287 | 12.7 % | 11.4 % |
| old results | 390287 | 390287 | 0.0 % | 0.0 % |
| repo map (1000 tokens) | 390287 | 466659 | -19.6 % | -17.3 % |

What it says:

- **Folded JSON** is as good as its input: this page repeats its styles. Output without repeats saves nothing.
- **Outlines** cost input in the long session, because its turns also read the same file whole. Without the outline that
  second read is a pointer, which is shorter than any outline. With repeated reads off, outlines save 5.2 %. The JVM has
  no parser, so these are the keyword outlines; the real ones were not measured.
- **Old results** need more than six turns to be old. The long session was run with other parts than the half that a
  clearing has to free: as much as is left, 9.9 % saved at cache prices; the half, 9.8 %; a quarter, 4.4 % lost;
  every turn, as the archive did, 76.2 % lost. So the half stays.
- **The [[k8-repo-map|repo map]]** is off as shipped, so here the run with it is the extra one, over a workspace of 500
  small files that fills its budget. The script looks nothing up less for it, so the row is its cost alone.
- **Compaction** was given a window that the session just fits, so it ran once, and late. It is there for the session
  that would not fit. At cache prices it costs more than it saves: the summary's request is not cached, and is weighed
  here at the price of the main model although a cheaper one writes it.

## Where it differs from the archive

| Subject | Archive | Here | Why |
|---|---|---|---|
| A text with no line short enough to show | the marker alone | the whole text | The answer of `expand` is cut the same way, so nothing could bring the line back |
| A repeated short output | always a pointer | the output | The pointer would cost more |
| `expand` repeated | a pointer | the text | It is how a pointer is followed |
| An old result | a text block in place of the result | a tool result with the marker as its text | Anthropic's API refuses a `tool_use` that the next message does not answer |
| When old results go | each turn, those of one more turn | together, when that frees enough | The prompt cache |
| A request still too long after compaction | the turn stops with `Budget` | it is sent | The limit is three quarters of the window and the estimate is rough |
| Old results when the limit is near | all but those of `keep_turns` go before a compaction | no extra step | The next turn would clear them anew, and the prompt cache with them |
| After a failed summary | paused until `/compact` | tried again in the next turn | One failed call should not turn it off for the session |
| A transcript too long for the summariser | ends with the facts read from tool calls | ends with the two ends of the transcript | Those facts are not ported yet |
| `/compact` during a turn | runs beside it | a notice | The turn compacts by itself when it has to |
| A conversation rewind | keeps the table | clears it | The pointer would name a result the model no longer has |
| The output of a plugin's own tool call | cut | whole | A program asked for it, not the model |
| A folded JSON result under the limit | says nothing of it | names its row | The model must be able to reach the raw text |
| A set of fields that repeats | always named | named when that is shorter | A name can cost more than two short fields |
| A JSON answer of `expand` | folded | whole | It is how the raw text is reached |
| A folded JSON result of `bash` | its lines are folded too | its lines stay | Lines that differ only in an id are different nodes |

## Left in K8

- In compaction: the files, errors and last request read from the tool calls instead of the model's memory
  (`compaction.strategy`), the list of archive rows that still expand, the running tasks and open todos, a retry after
  the provider refused a request as too long, and the plugin advice to compact earlier (`decide.compact`).
- Subagents and background tasks, the rest of the [[k8-repo-map|repo map]], LSP diagnostics, worktrees.
- A tokenizer: the bench counts with cox's own estimate. Measurements with a real model and real sessions.

## How to check

```sh
./gradlew :core:jvmTest --tests "cox.core.ShownTest" --tests "cox.core.VisibleTextTest" \
  --tests "cox.core.JsonFoldTest" \
  --tests "cox.core.Microcompact*" --tests "cox.core.CompactionTest"
mise run bench:context
```
