---
title: "K4 Storage, archive, memory"
tags:
  - cox
  - spec
---

# K4 Storage, archive, memory

Status: **done**: the store, `cox stats`, checkpoints and rewind, and `:memory`. A binary runs none of it in a
session until session assembly in K5 (see [[#Left for K5|Left for K5]]).
Exit check ([plan.md](../plan.md), section 7): `cox stats` and the archive's store tests at parity. Issue: [#107](https://github.com/pyrlyn/cox/issues/107); archive phases P10 (memory, #12), P16 (concurrent
sessions, #18), P26 (checkpoints and rewind, #28); vector memory #94 and #95.

## What the archive had

`cox-store` at `1e4aa23`: 4,500 lines of Rust over diesel, ten migrations (139 lines of SQL) and 53 tests. One
SQLite file, `~/.cox/cox.db` (`COX_HOME` moves it), beside `sessions/<id>.jsonl` rollouts and `archive/<id>` blobs.

| Part | Archive file | Tests | Lands in |
|---|---|---|---|
| Open: WAL with a retry, `busy_timeout`, foreign keys, a time-boxed `quick_check`, refusing a newer schema, migrations | `lib.rs` | 6 | `:store` |
| Sessions (create, title with its source, ACP agent, latest for a folder) and the rollout writer (fsync every 16 lines, a cut last line dropped) | `lib.rs`, `rollout.rs` | 9 | `:store` |
| Usage ledger and the `cox stats` queries (projects, periods, top tools, the session tree, spend) | `lib.rs`, `queries.rs` | 6 | `:store`, `cox stats` in `:cli` |
| Tool-output archive: up to 16 KiB inline, larger in a file; SHA-256 checked on every read | `lib.rs` | 2 | `:store` |
| Full-text search over rollouts and memory (FTS5), the user prompts, the session list | `fts.rs` | 1 | `:store` |
| Checkpoint rows (pre-images, created, deleted, turn markers) | `lib.rs` | 1 | `:store` |
| Checkpoints before a mutating call, rewind, redo, file and hunk revert (`cox-core` `checkpoint.rs`, `rewind.rs`) | `cox-core` | 18 | `:core` |
| Git snapshots of the workspace in a private repository (`cox-tools` `checkpoint.rs`) | `cox-tools` | 7 | `:tools` |
| Memory: upsert, search, files a fact names lifting it in the ranking | `lib.rs`, `memory.rs` | 8 | `:store` |
| Memory files, the budgeted index, `memory_save`, `memory_search`, `memory_get`, extraction's parse and dedup | `cox-ext`, `cox-tools`, `cox-core` `memory*.rs` | 17 | `:memory` |
| Session locks between processes, with the holder's name | `lock.rs` | 8 | `:store` |
| Change feed for a second process (`data_version`) | `watch.rs` | 3 | `:store` |
| Plugin grants and state, cloud runs, MCP tool trust, refine events | `lib.rs`, `cloud_runs.rs`, `mcp_trust.rs`, `refine.rs` | 9 | K5, K7 and K8, with the code that uses them |

## Design

- **SQLite through SQLDelight.** Queries are SQL in `.sq` files that SQLDelight checks against the schema at build
  time and turns into typed Kotlin; the schema is the migrations (`.sqm`), so code and file cannot disagree. This is
  the query layer of the "no raw SQL" rule. What it cannot express stays as raw SQL in `:store` with a comment:
  `PRAGMA`s, and `MATCH` input that FTS5 needs quoted.
- **One SQLite everywhere.** The kit's `db-sqldelight` runs the generated code on a kit `Db`; on macOS and Linux that
  is `db-room`, androidx.sqlite with its own bundled SQLite (FTS5 included), so no system `libsqlite3` is linked.
  Windows gets `db-native` (Conan-built SQLite) with Windows parity (#126); until then the store refuses to open on
  Windows with `StoreError.Open`. The JVM test target runs the same queries on one JDBC connection
  (`OneConnectionDriver`): SQLDelight's file driver hands out a fresh connection outside its own transactions, which
  loses the store's `BEGIN IMMEDIATE`.
- **Files through kotlinx-io.** Rollouts, archived blobs and the store's directories go through
  `kotlinx.io.files.SystemFileSystem`, which covers JVM, POSIX and Windows. The cross-process session lock is the
  kit's `fs.FileLock` on native targets and `FileChannel.tryLock` on the JVM test bed.
- **One process drives a session.** `claimSession` takes the OS lock on `locks/<id>.lock` and writes the holder
  (pid, surface, since) into it; a second process gets `Claim.Busy` with the holder. A holder file it cannot read is
  an unknown holder, never an error. Within one process the claim is counted, so nested claims share the lock.
- **Change feed.** `changes(since)` compares `PRAGMA data_version`, which moves only when another connection
  commits, so a surface sees another process's writes without polling the tables.
- **`cox stats`** reads the store under `COX_HOME` (else `~/.cox`): the whole ledger, `--day`, `--month`,
  `--project [SLUG]`, `--session ID` and `--session ID --cache`, as a table, `--json` or `--csv`, with the archive's
  column and field names. A hand parser serves until the command line moves to the kit's parser in K5.
- **Test helpers in `:store-testkit`**: the scratch home, the ticking clock and the session row, shared by the store's
  tests and the tests of every command that reads the store.
- **Schema version is `PRAGMA user_version`**, written in the migration's own transaction under `BEGIN IMMEDIATE`.
  A file whose version is above the binary's is refused with `StoreError.SchemaNewer`, as in the archive.
- **One migration for K4.** `1.sqm` is the sum of the archive's migrations 1, 2, 3, 5, 6 and 9. The tables of later
  milestones come as later migrations with the code that uses them. cox does not open the archive's `cox.db`: its
  migration table was diesel's, and nothing promised to carry it over.

## Checkpoints and rewind

- **The loop decides when, the tools decide how.** `cox.protocol.Checkpointer` is the seam: `:core` asks for the
  pre-images of the paths a call names, or for a snapshot before and after a call that names none (a shell
  command), and archives what changed; `GitCheckpointer` in `:tools` answers with git. Calls that change files
  without naming them run one at a time, so two snapshots never overlap.
- **A row exists before the write.** The pre-image is archived and its checkpoint row inserted before the call runs;
  a turn marker row is written when a turn starts, so a resumed session knows every turn number already used.
- **Snapshots stay out of the workspace.** Each root gets a bare repository under `<cox home>/checkpoints/<digest>`;
  when the root is itself a git checkout, its object store is borrowed through `GIT_ALTERNATE_OBJECT_DIRECTORIES`,
  so a snapshot writes trees, not blobs. Git runs on plain pipes with a timeout and an output cap (the kit's
  `process`), never under a terminal.
- **A missing git costs the feature, never the turn.** The first failure warns once ("checkpoints off for this
  session"), and the session runs on.
- **Rewind, redo and revert** go through `Rewinder` in `:core`: a rewind restores files and, if asked, cuts the
  conversation at the turn; a file revert puts one file back to before a turn; a hunk revert asks the surface's
  `HunkReverter` for the file with one hunk put back and refuses if the file changed since the surface drew it.

## Memory

- **One owner of the format.** `:memory` writes the fact files (`---` front matter with `name`, `description`,
  `type`, then the body), rebuilds `MEMORY.md` from the folder and reads both back; the memory tools live in the same
  module. The archive kept the format in `cox-ext` and a mirror of it in `cox-tools`, held together by a test.
- **Recall costs no model call.** `indexText` gives the index for the system prompt within a token budget, whole
  entries only and a "… N more" line when it stops short, and a session reads it once, when it opens, into the end of
  the instructions block (`promptIndex`; nothing when memory is off, the budget is 0 or there is no fact);
  `memory_search` asks the store first, with facts linked to the files this session read or edited lifted, then
  scans the files for what the index missed; `memory_get` reads one fact's body.
- **A fact links files only through confinement.** The words of a body that look like paths pass the tools'
  `ConfinedFiles` and must be files under the workspace, so a fact cannot point at `/etc/passwd`.
- **Extraction is opt-in and pays for a model call**, so only its pure half is here: parsing the answer into
  candidates and the trigram dedup against the store. Running it at shutdown is session assembly (K5).

## Differences from the archive

| Archive | cox | Why |
|---|---|---|
| `quick_check` stopped by a SQLite progress handler after 200 ms | `quick_check` runs on files up to a size limit; a larger file opens unchecked with a warning | The kit driver has no progress handler or interrupt. The intent, not holding up open on a large healthy file, holds |
| Diesel's `__diesel_schema_migrations` table | `PRAGMA user_version` | SQLDelight's versioning; one number says the same |
| `migrations` table in the first migration | Dropped | Never written by the archive's code |
| An append after a cut-short last rollout line glued the new event onto the broken line, and the next read dropped both | The cut line is removed (an atomic rewrite) before the append | Bug found while porting; the test came first |
| Two processes opening a fresh home at once could fail on the folder the other one had just made | Creating the store's folders tolerates one that appeared meanwhile | Bug found while porting; the test came first |
| A lock holder file with a pid of the wrong JSON shape failed the read | An unknown holder | Bug found while porting; the test came first |
| Lock and change-feed tests start a child process | A second open file or a second connection in the same process | The OS lock and `data_version` are per open file and per connection, so this is the same case without spawning |
| `--cache` without `--session` was ignored | A usage error | A flag that silently does nothing hides a typo |
| Pre-image digests and the checkpoint folder name from Rust's `DefaultHasher` or SHA-256 in two places | `contentDigest` (SHA-256) in `:protocol`, used by the archive, the hunk revert check and the folder name | One digest, stable across builds; `DefaultHasher` is not |
| A resumed session numbered its next turn from the conversation, so after a rewind it reused the rewind's own turn number and two turns shared checkpoint rows | The next turn number is past both the conversation and the last checkpoint row | Bug found while porting; the test came first |
| A rewind while a turn ran raced the turn's own writes | Refused with a notice while a turn holds the session | The restore and a running call would write the same files |
| `memory_save` replaced one index line; the extension rebuilt the index from the folder | Both rebuild from the folder | One way to write the index; a concurrent save only delays an entry |
| The index was appended to the volatile block, after the last system breakpoint | It ends the instructions block, after the instruction files and the skills index | It is read once per session, so it stays cached; a saved fact changes only the tail of the block, in the next session |
| `memory_get` held a store it never read | It takes the memory folder only | Dead parameter |
| A file search counted term hits on bytes and cut the excerpt on characters | Characters throughout | A multi-byte character before the hit moved the excerpt |
| Costs rounded by `format!("{:.4}")` | `formatDecimal`, ties away from zero | Kotlin/Native has no `String.format`; the archive's half-to-even shows only on exact binary ties, which costs never are |

## Parity

| Part | Archive tests | cox tests |
|---|---|---|
| Open, migrations, refusing a newer schema, FTS5 on the platform SQLite | 6 | 6 |
| Sessions and rollouts | 9 | 9 |
| Usage ledger, stats queries, full-text search, checkpoint rows | 8 | 16 |
| Tool-output archive | 2 | 6 |
| Memory | 8 | 8 |
| Session locks | 8 | 6 |
| Change feed | 3 | 2 |
| `cox stats` (`stats.rs`, `run_cli.rs`) | 6 | 8 |
| Checkpoints and rewind in the loop | 18 | 21 |
| Git snapshots (`cox-tools` `checkpoint.rs`) | 7 | 6 |
| Memory files, index, tools and extraction | 17 | 17 |

The lock and change-feed tests of the archive that spawn a child process are folded into the in-process cases above;
the plugin, cloud, MCP and refine tests move with their tables. Store and `cox stats` tests pass on the JVM and on
macOS; `mise run check` compiles and links them for Linux and Windows. The archive's warm-snapshot benchmark, an
ignored test, is not ported: measurements wait for the benchmark tasks.

## Left for K5

Everything above is a library with its tests. Putting it into a running session is session assembly
([#107](https://github.com/pyrlyn/cox/issues/107) closes with this, the wiring lands with K5):

- installing `GitCheckpointer` and the memory tools in the tool set, and a surface's `HunkReverter`;
- the memory index in the instructions block, with the instruction files: **done**, see [Memory](#memory); of the
  config it reads `memory.enabled` and `context.memory_budget_tokens`. `memory.dir` and the extraction and salience
  keys are checked by the schema and not read yet;
- running extraction at shutdown on the `memory` job and saving what survives the dedup.

## Not in K4

- The tables of plugin grants and state (K7), cloud runs (K7), MCP tool trust (K5) and refine events (K8).
- Vector memory: [#94](https://github.com/pyrlyn/cox/issues/94) and [#95](https://github.com/pyrlyn/cox/issues/95)
  are decided by the measurement gate below, not built ahead of it.

## Vector memory gate

The archive never merged vector memory (draft #488, benchmark #503). Memory search is FTS5 plus the file-link lift.
A vector index is added only when a measured set of real memory queries shows FTS5 missing answers that embeddings
find, at a footprint the plan's budgets allow; until then the gate stays closed.

## How to check

```bash
mise run check
```

The exit check runs the linked binary on a ledger:

```bash
mise exec -- ./gradlew :cli:linkDebugExecutableMacosArm64
COX_HOME=<a cox home> modules/cli/build/bin/macosArm64/debugExecutable/cox.kexe stats
```
