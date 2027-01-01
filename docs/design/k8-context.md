---
title: "K8: context economy"
tags:
  - cox
  - spec
---

# K8: context economy

Status: **started**. What a tool result costs a request is limited: a long result is cut, a repeated read becomes a
pointer. The rest of the milestone is listed under [[#Left in K8|Left in K8]].

The exit check in [plan.md](../plan.md) is a bench table with measured numbers, so no saving is claimed here yet.
Tracking issue: [#111](https://github.com/pyrlyn/cox/issues/111).

## The rule

**Nothing is lost.** The loop archives every tool output whole before anything shortens it, and what stands in its
place names the archive row, so `expand` (which asks nobody for approval) shows the rest. A result that could not be
archived is never shortened.

Shortening happens once, when the result is recorded. The event log, the history, a resumed session and every
surface hold the same text, and the prompt prefix a provider cached does not move later.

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

## Where it differs from the archive

| Subject | Archive | Here | Why |
|---|---|---|---|
| A text with no line short enough to show | the marker alone | the whole text | The answer of `expand` is cut the same way, so nothing could bring the line back |
| A repeated short output | always a pointer | the output | The pointer would cost more |
| `expand` repeated | a pointer | the text | It is how a pointer is followed |
| A conversation rewind | keeps the table | clears it | The pointer would name a result the model no longer has |
| The output of a plugin's own tool call | cut | whole | A program asked for it, not the model |
| A JSON value on one line | folded as a tree | whole | `json_tree.rs` is not ported yet |

## Left in K8

- Folding of JSON output, microcompaction of old results, compaction and the summary it writes.
- Subagents and background tasks, the repo map, LSP diagnostics, worktrees.
- The bench that measures all of it.

## How to check

```sh
./gradlew :core:jvmTest --tests "cox.core.ShownTest" --tests "cox.core.VisibleTextTest"
```
