---
title: "K8: subagents"
tags:
  - cox
  - spec
---

# K8: subagents

Status: **started**. The model can hand a task to a subagent and wait for its answer. Messages, background answers and
the rest are listed under [[#Left|Left]]. The other half of the milestone is [[k8-context|K8 Context economy]].
Tracking issue: [#111](https://github.com/pyrlyn/cox/issues/111).

## What it is

`agent` is a deferred tool, found through `tool_search`. It starts a session of its own for one task and returns only
that session's answer, so what the subagent read on the way never enters the conversation:

```json
{"preset": "explore", "task": "Find where the budget is checked; answer with file:line", "budget_usd": 0.05}
```

- `AgentTool` in `:core` is the tool, `Subagent` runs one task. They are in the core because a subagent is the loop, not
  I/O. The archive had them in `subagent.rs`.
- The presets are the definitions `:ext` reads from `agents/<name>.md`, the shipped `explore` and `shell` first. A
  disabled one is not offered. Without a definition there is no tool.
- The subagent sees the instruction files, the definition's text and the task. It does not see the conversation.
- The answer is a tool result like any other: archived whole, and cut when it is long, with `expand` for the rest.
- The subagent's session has its own rollout, and its row holds its parent's id and its name (`explore-1`).
  `--continue` never picks it.

## What it may do

**Never more than the session that started it.**

| What | Rule |
|---|---|
| Tools | Those of the parent the definition names, by cox's or Claude Code's name; all of them when it names none. Never `agent`, so the depth is one. Never `ask_user` |
| Permission mode | The narrower of the definition's and the parent's. The parent's mode stays a ceiling while the subagent runs: once the parent is in plan mode, its next write is refused |
| Rules, approval policy, sandbox, roots | The parent's |
| Grants | None of the parent's. One given to the subagent ends with it and is not the parent's |
| Hooks | The parent's `PreToolUse` and the other tool hooks run for its calls. `SubagentStart`, which may block, and `SubagentStop` stand for the session and prompt hooks |
| Tier | The definition's, or the parent's when that is cheaper. A shipped preset takes the tier of its job in `[jobs]` |
| Provider calls | 30 for a task, or `core.max_turns` when that is less |
| Budget | `budget_usd`, by default a quarter of what the session has left, and never more than is left |
| At once | `core.max_concurrent_subagents` (8) |

A definition that asks for a wider mode or a deeper tier still runs, and a notice says with what.

The budget is set aside when the subagent starts, so several started together cannot be promised the same money. What it
spent is then the parent's spending.

The `agent` call itself is judged by the riskiest tool it lends: `explore` as a read, `shell` as a command, which
plan mode refuses. A rule such as `Agent(explore)` speaks of one preset. A call that can write is
checkpointed like a command, so a rewind of the parent undoes the subagent's changes too.

## What the person sees

- `TaskCreated` and `TaskCompleted`, with the cost, on the parent's stream, and one line of output for each tool call.
- A call of the subagent that needs an approval is asked on the parent's surface with the subagent's name. The prompt has
  a call id of its own there, so an answer cannot reach another call.
- The subagent's warnings, with its name.
- An interrupt stops the subagent, closes its prompt and leaves its rollout with an interrupted turn.

An answer cut short by a limit is marked as such. A failed or refused subagent is a failed tool call.

## Where it differs from the archive

| Subject | Archive | Here | Why |
|---|---|---|---|
| Parent narrowed while a subagent runs | the subagent keeps its mode | narrowed with it | It may never do more than its parent |
| Subagents started together | each may be given all that is left | the parts are set aside | Their sum could pass the cap |
| A definition on a deeper tier | runs there | runs on the parent's | "Never up" holds for a file too |
| An answer over the cap | summarised by the cheap model | cut, with the archive row | The one way long results are shown; no further call |
| A relayed approval | the subagent's call id | an id of its own | Two sessions must not share one |
| `tools` and `tier` in the call | may narrow | not there yet | Not needed for the first part |

## Left

- Background subagents and `collect`, follow-up messages (`send_message`, hop and message limits), resuming a finished
  one.
- `tools` and `tier` in the call, `isolation: "worktree"`, questions from a subagent to the person.
- Dispatch to the external and cloud agents of K7, a plugin's `[[agents]]`, `@name` in the terminal.

## How to check

```sh
./gradlew :core:jvmTest --tests "cox.core.AgentToolTest"
./gradlew :session:jvmTest --tests "cox.session.ExtensionsSessionTest"
```
