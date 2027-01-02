---
title: "K1: protocol and core loop"
tags:
  - cox
  - spec
---

# K1: protocol and core loop

The second milestone of the [plan](../plan.md#7-milestones): a session that runs turns, calls tools, asks
permission, can be interrupted and resumes, with no network and no real tool. Exit check: **the archive's
scripted-session scenarios pass offline**. Issue: [#104](https://github.com/pyrlyn/cox/issues/104); archive
phases P2 ([#3](https://github.com/pyrlyn/cox/issues/3)) and the routing core of P9.

## What the archive had

`cox-core` is not a reducer. `Session::step` is an imperative async loop over state behind a mutex; the live
history is pushed by hand in one place and rebuilt from the rollout in another (`rollout.rs`), and a test
(`resume_builds_identical_request`) keeps the two in step. I/O goes through traits in `cox-protocol`. Tests drive
it with a scripted provider (TOML scenarios), four stub tools and an in-memory store, and pin the event stream
with insta snapshots.

Two gaps in the archive, found while reading it:

1. An interrupt during the provider stream ends the turn with `Error`, not `Interrupted`: the provider returns
   `Cancelled` and the loop has no case for it. The archive's plan (section 1.3, rule 3) asked for `Interrupted`.
2. An interrupted tool batch leaves an assistant `tool_use` in the history with no `tool_result` after it. The
   archive pins this (`resume_interrupt_drops_unflushed_tool_results`).

## Modules

| Module | Holds | From the archive |
|---|---|---|
| `:protocol` | The wire contract (`Submission`, `Event`, `Content`, `Request`, `ProviderEvent`, ids, errors), the interfaces `Provider`, `Tool`, `Store`, `Archive`, `Hook`, the config sections the loop reads, the rollout line format | `cox-protocol`, the line format of `cox-store` |
| `:tokens` | The byte-count estimate of a request | `cox-tokens` |
| `:core` | `Session`, the history fold, context assembly, the router, the permission decision, budgets, `MemoryStore` | `cox-core`, the decision core of `cox-permission` |
| `:provider-testkit` | The scripted provider and its scenario format | `cox-provider-testkit`, `cox-provider::scripted` |

`:tokens` is new in the module table. The plan put `cox-tokens` into `:core`, but the scripted provider (and
every real provider in K2) estimates a request too, and a provider may not depend on `:core`. It sits below
both, as the crate did.

## Decisions

**Wire format.** Every type keeps the archive's JSON shape: `type` tags in snake_case, the same field names and
order, the same optional keys. An archive rollout or snapshot decodes, and re-encodes to the same JSON. The test
is `SnapshotWireTest`, over the archive's recorded event streams. One `Json` instance, `CoxJson`, holds the
settings. `Event::Advised` waits for `:plugin-api` (K7).

**Streams are flows, cancellation is cancellation.** `Provider.stream(request)` returns a cold
`Flow<ProviderEvent>`; a failure is a `ProviderException`. `Tool.call` is a suspend function that throws
`ToolException`. Neither takes a cancellation token: cancelling the collector or the call is the interrupt, and a
tool cleans up in `finally`. This replaces `CancellationToken` and the mpsc sinks.

**The caller's coroutine runs the turn.** `Session.submit` with a `UserTurn` runs the turn and returns when it is
over; the session starts no coroutine of its own and needs no scope, so structured concurrency is the caller's:
cancel the coroutine that submitted the turn and the turn ends `Interrupted`. A mutex lets one turn run at a
time. Control submissions (`Interrupt`, `Approve`, mode and model changes) come from other coroutines while the
turn runs and are handled at once. Two more locks keep that safe on any dispatcher: one orders "append to the
rollout, fold, send" so the three always agree, one guards the dials a submission may turn (overrides, the
interrupt signal, pending approvals). The event stream is a bounded channel (256, the archive's size): a turn
waits when nobody reads it.

**State is a fold of events.** The history is not pushed by hand. `History` is a reducer over `Event`; the
session applies every event it emits to its own `History`, and resume applies the rollout's events to a fresh
one. The request a resumed session assembles equals the live one by construction, which is the archive's
invariant 6 without a second code path. An event may reach the rollout only (the mode a session opens in) or the
stream only (the `SessionStarted` a resumed session repeats, the notice about a truncated line). The pure pieces
are plain functions and are tested as such: `History.apply`, `Router.pick`, `Permission.decide`,
`Context.assemble`, `Budget.decide`, `Schedule.groupByPath`, `Lineage.fork`, `Rollout.encode`/`decode`.

**Tool batches.** The calls of one answer are announced and gated one after another, in the model's order, so
two questions never race. Then they run: a call that is exclusive, or writes and cannot name its paths, runs
alone and first; the rest run at once, calls on the same path in a row, at most `parallel_tools` at a time. The
results are reported in the model's order whatever order they finished in.

**Interrupt.** Each turn has an interrupt signal. The three places a turn waits race against it:

| Waiting on | On interrupt | Events |
|---|---|---|
| The provider stream | The collector is cancelled | The open items are closed, then `TurnDone{Interrupted}`. Text that had streamed stays in the history |
| An approval | The answer is `Deny{"interrupted"}` | `ApprovalDecided`, the failed tool result, `TurnDone{Interrupted}` |
| A running tool | The call is cancelled | `ToolCallDone` with the output `cancelled`, then `TurnDone{Interrupted}` |

The first row fixes gap 1 (test first: `interruptDuringTheStreamEndsTheTurnInterrupted`). Gap 2 was kept as the
archive had it in K1 and fixed in K2: the fold answers every `tool_use`
([[k2-providers#A tool_use is always answered|k2-providers.md]]). `Session.end()` cancels everything the
session started, as `Session::end` did.

**Rollout.** One JSON object per line, `{"seq", "ts", "event"}`, the archive's format. `Rollout.decode` drops one
unparseable last line and says so; an unparseable middle line is an error. K1 has the format and `MemoryStore`,
which keeps the rollout as encoded lines so every test goes through JSONL. The file writer and its fsync policy
arrive with `:store` (K4), when a file library is approved.

**Fork and hand-off.** A fork is a new session whose rollout starts with the parent's events up to a turn; a
hand-off is a new session whose history starts with one `Summary` item. Both are functions over events
(`Lineage.fork`, `Lineage.handoff`), so they need nothing K1 lacks. `Session.child` opens the new session from
those events and writes `SessionRow.parentId`. The summary text itself comes from the `compact` job (K8).

**Permission.** The loop needs a verdict per call: allow, deny or ask. K1 ports the decision steps that need no
rule: the modes (`bypass`, `plan`, `auto`, `default`), session grants with the word-boundary prefix rule, the
`untrusted` and `never` policies, the risk default. The rule lists (`allow`, `ask`, `deny`), compound-command
segments from the bash parser and the sandbox cells of the matrix are K3, with the archive's table tests.

**Scenarios.** The TOML files are copied from the archive unchanged (`mise run fixtures:import`). cox has no
TOML parser until K5, so each file has a JSON twin generated by `scripts/archive_fixtures.py`, and
`mise run fixtures:check` fails on drift. Kotlin/Native tests have no resources and common code has no file API:
the `embedFixtures` task turns the fixture directory into a Kotlin object for the tests.

**Snapshots.** `kotlin-snapshot` is approved but not wired in yet: it is only consumable as an included build,
which pulls in Kotlin 2.4.21, a JDK 21 toolchain and two more Gradle plugins, and needs a second repository
checked out in CI (the open question of [[dependencies|dependencies.md]], section 5). K1 compares the archive's
`.events.snap` files as JSON trees after the same redaction the archive's tests applied (ids, timings, token
counts), which is what those snapshots assert. `kotlin-snapshot` comes in with the first text snapshots (K5
output fixtures, K6 screens).

## Where the loop differs from the archive

Each of these has a test.

| What | The archive | cox |
|---|---|---|
| Interrupt during the provider stream | `TurnDone{Error}` | `TurnDone{Interrupted}`; open items are closed and streamed text stays in the history |
| An interrupt arrives between two tool calls of a batch | The next call still starts | No call starts after the interrupt |
| `MessageStart` and `Retrying` from a provider | Open the reply item | Open nothing: the reply item opens at the first content |
| A provider stops with `Refusal` | Reported as `EndTurn` | `TurnDone{Refusal}` |
| A tool throws something it did not declare | The session fails | A failed tool result, `tool <name> failed: <message>` |
| `AllowForSession` after an edit | Grants the call as the model wrote it | Grants the edited call, the one the user saw |
| `SwitchModel` to a tier that cannot be routed | `submit` fails | Checked first; an `Error` event, the session stays where it was |
| A submission the loop does not handle yet | Depends on the submission | A `WARN` notice, `<Name> is not supported yet` |
| A turn refused before its first call (THINK without consent, unknown provider) | No turn number | Takes a turn number, so the rollout shows it |
| An interrupted tool batch (gap 2, [#118](https://github.com/pyrlyn/cox/issues/118), since K2) | The `tool_use` stays without a `tool_result` | The batch keeps its results and every unanswered call gets an error result |

Kept as the archive had it, and still open:

- an interrupted stream writes no usage row, because the provider reported none;
- resume restores the permission mode and the grants, not the model and effort overrides or the money spent.
  The budget needs the usage ledger (`:store`, K4).

## Scenarios in K1

| Scenario | Checks | Compared with |
|---|---|---|
| `text_only`, `one_tool`, `three_parallel` | The loop, tool batches, results in one message | The archive's event snapshot |
| `provider_error`, `max_turns` | Error and limit stops | The archive's event snapshot |
| `interrupt` | Interrupt while a tool runs | The archive's event snapshot |
| `ask_then_approve`, `ask_then_deny` | The approval round trip | The archive's event snapshot |
| `allow_for_session`, `revoke_grant` | Session grants | The archive's assertions |

`big_tool_output` came with the cut of long results in K8 ([[k8-context|K8]]).

Left to the milestone that brings what they need: `checkpoint_*`, `rewind_two` (K4: checkpoints, rewind);
`reread*`, `subagent_*`, `secret_tool_output`, `budget_hit` with real prices (K8 and K3);
`same_path_batch`, `confined_exec`, `allow_for_session_bash` (K3: real tools, the sandbox and the bash parser).

## Not in K1

Hooks (the interface exists; the loop calls it from K7), compaction and microcompaction, subagents and
background tasks, the repo map ([[k8-repo-map|K8]]), image attachments (added in K2), redaction of the rollout copy (K3, with
`:sanitize`),
telemetry spans (K11), auto titles, `/init`. Each is a call site in the archive's `step` and is added where the
plan puts it.

## How to check

```bash
mise run check                                 # everything CI runs
mise exec -- ./gradlew :core:jvmTest           # the loop and the scenarios, no native link
mise exec -- ./gradlew :core:macosArm64Test    # the same as native code
```
