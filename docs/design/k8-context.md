---
title: "K8: context economy"
tags:
  - cox
  - spec
---

# K8: context economy

Status: **started**. What a tool result costs a request is limited: a long result is cut, a repeated read becomes a
pointer, an old result becomes a marker. The rest of the milestone is listed under [[#Left in K8|Left in K8]].

The exit check in [plan.md](../plan.md) is a bench table with measured numbers, so no saving is claimed here yet.
Tracking issue: [#111](https://github.com/pyrlyn/cox/issues/111).

## The rule

**Nothing is lost.** The loop archives every tool output whole before anything shortens it, and what stands in its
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
repeats, because its digits are what tells two diagnostics apart. Nothing else is folded: an edit has to match what
`read` and `grep` showed.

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
what is left pays for itself after about 23 provider calls, and sooner when the cache had expired anyway. That is
arithmetic, not a measurement; the bench of this milestone decides whether the half is right.

Which turns are cleared is computed from the messages alone, by playing the session forward turn by turn. No state is
kept and no event is written, so a resumed session sends what the live one did. A clearing also empties the table of
repeated reads: a pointer should not send the model to a result the request no longer carries.

## Where it differs from the archive

| Subject | Archive | Here | Why |
|---|---|---|---|
| A text with no line short enough to show | the marker alone | the whole text | The answer of `expand` is cut the same way, so nothing could bring the line back |
| A repeated short output | always a pointer | the output | The pointer would cost more |
| `expand` repeated | a pointer | the text | It is how a pointer is followed |
| An old result | a text block in place of the result | a tool result with the marker as its text | Anthropic's API refuses a `tool_use` that the next message does not answer |
| When old results go | each turn, those of one more turn | together, when that frees enough | The prompt cache |
| A conversation rewind | keeps the table | clears it | The pointer would name a result the model no longer has |
| The output of a plugin's own tool call | cut | whole | A program asked for it, not the model |
| A JSON value on one line | folded as a tree | whole | `json_tree.rs` is not ported yet |

## Left in K8

- Folding of JSON output, compaction and the summary it writes.
- Subagents and background tasks, the repo map, LSP diagnostics, worktrees.
- The bench that measures all of it.

## How to check

```sh
./gradlew :core:jvmTest --tests "cox.core.ShownTest" --tests "cox.core.VisibleTextTest" \
  --tests "cox.core.Microcompact*"
```
