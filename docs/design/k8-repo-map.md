---
title: "K8: repo map"
tags:
  - cox
  - spec
---

# K8: repo map

Status: **works, off by default** (`context.repomap_budget_tokens = 0`). It is a part of
[[k8-context|K8 Context economy]]. Tracking issue: [#111](https://github.com/pyrlyn/cox/issues/111).

## What it is

A list of the repository's files with the names each one defines, the recently changed files first. A model that has it
can open the right file without searching for it:

```
<repo_map>
src/auth.rs
  12-40: pub fn login(user: &str) -> Result<Session, AuthError>
  44-61: fn check(token: &str) -> bool
src/main.rs
  3-9: fn main()
… 212 more files
</repo_map>
```

- `RepoMapBuilder` in `:tools` draws it: the walk of `glob`, the order from `RecentChanges`, the names from
  `Outlines.names` in `:syntax`.
- `RepoMaps` in `:core` decides when. The core reads no files, so it reaches the builder through the `RepoMapper`
  interface of `:protocol`, and `:session` joins the two.
- `context.repomap_budget_tokens` caps the text, at four bytes a token, like the other budgets of the block.

## Where it stands and when it changes

The map is the last part of the instructions block, the third of the four in the system prompt. Everything before it
stays as it was when it changes, and nothing of it depends on the time, so the provider's prompt cache keeps hitting.

It is drawn at three moments and never on its own:

| When | Why then |
|---|---|
| Before the first turn | There is nothing cached yet |
| `/repomap refresh`, between turns | The person asked. A map that comes out the same is not replaced, and the cache holds |
| After a compaction | The provider reads the conversation anew anyway |

Edits of the session do not change it. The model sees those in its own tool results.

The text goes to the archive first, then `RepoMapBuilt` with the row, then the first request that carries it. A resumed
session and a fork read that row back, so they send the same bytes. When the row is gone they go on without a map and
say so; drawing another one would change the prefix without being asked.

An interrupt stops the drawing, and the next turn tries again. A workspace with nothing to map is not searched again
in every turn. Whatever goes wrong is a notice at most.

## What may be in it

The map reads files without a `read` the person could see, so it is stricter than `read`:

- Every path goes through `ConfinedFiles` with the session's roots. The walk follows no link and leaves out what the
  ignore files name.
- A file is in only when the permission rules let a `read` of it pass without a question. One under a `deny` or an `ask`
  rule is left out, name included.
- Files over 32 KiB, which is what one `read` shows, and binaries are skipped.
- A name is a declaration and not its value: what a grammar did not read ends before `=`. The rows pass the sanitizer
  and the secret filter and are cut at 160 characters.
- A file whose name holds a line break, a tab or a control character is left out.

Git is read, never written: no index refresh, no connection, and no program that the repository's settings name. Where a
content filter cannot be switched off, the uncommitted files are not asked for and the commits alone give the order.

**Order.** Uncommitted files, untracked ones included; then the files of the last 50 commits, newest first; then the
rest by path. Outside a repository the paths alone give the order.

**Budget.** A file whose names do not fit is listed by its path. The first path that does not fit ends the map, and a
last line counts what is left.

A subagent gets no map: it was given one task, not the repository.

## Measured

[[k8-context#Measured|The bench]] has a row for it: a map that fills 1000 tokens costs 15.2 % more input in one long
session and 19.6 % in six short ones, 10.9 % and 17.3 % at cache prices. The scripted model looks nothing up less for
it, so this is the cost alone: what the map saves in searches has to be measured with a real model. Until then it
stays off.

## Where it differs from the archive

The archive's `repomap.rs` in `cox-tools` and `cox-core`.

| Subject | Archive | Here | Why |
|---|---|---|---|
| Files under an `ask` rule | in the map | left out | Nobody was asked |
| A file whose names do not fit | ends the map | listed by its path | One large file at the top used up the map |
| Long or odd rows | as they are | sanitized, filtered for secrets, cut at 160 characters | They stand in every request |
| A row found without a grammar | with its value | ends before `=` | `export TOKEN=…` in a script |
| File names with control characters | in the map | left out | A name could forge a line |
| Names with other than ASCII letters | quoted by git, so never ranked | ranked | Git is read with `-z` |
| Settings of the repository | as configured | no programs, no connection, no index refresh | A look at a folder runs nothing of it |
| Roots | the working directory | the session's roots | As every tool |
| A resumed session with the budget at 0 | keeps its map | none | 0 means off |
| An interrupt | waits for the map | stops it | The person asked |
| A refresh after a resume | compared with nothing | compared with the archived map | An unchanged map keeps the cache |

The same as there: off by default, the order, the 50 commits, the sizes, no map for subagents, no refresh during a turn.

## Left

- The order by references between files (the archive's T59.4, which was never connected to a session).
- The map's own share in the context overlay; it counts as part of the instructions.
- A rule added later does not take a file out of a map that is drawn already; `/repomap refresh` does.
- On Windows cox has no confined files yet, so there is no map.
- A measurement with a real model.

## How to check

```sh
./gradlew :tools:jvmTest --tests "cox.tools.RepoMap*" --tests "cox.tools.RecentChanges*"
./gradlew :core:jvmTest --tests "cox.core.RepoMapsTest"
./gradlew :session:jvmTest --tests "cox.session.RepoMapSessionTest"
mise run bench:context
```
