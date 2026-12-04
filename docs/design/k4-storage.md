# K4 Storage, archive, memory

Status: **store and `cox stats` done; the tools and memory over the store next** (see [Still in K4](#still-in-k4)).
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
| Checkpoint rows (pre-images, created, deleted, turn markers) | `lib.rs` | 1 | `:store`; rewind in `:tools` |
| Memory: upsert, search, files a fact names lifting it in the ranking | `lib.rs`, `memory.rs` | 8 | `:store`, `:memory` |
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

The lock and change-feed tests of the archive that spawn a child process are folded into the in-process cases above;
the plugin, cloud, MCP and refine tests move with their tables. Store and `cox stats` tests pass on the JVM and on
macOS; `mise run check` compiles and links them for Linux and Windows.

## Still in K4

The rest of [#107](https://github.com/pyrlyn/cox/issues/107) builds on this store and comes in the next K4 pull
request, before K5:

- the `expand` tool over the tool-output archive;
- checkpoints and rewind as tools, including shell changes;
- `:memory`: memory files and recall at zero model cost by default;
- `:core` writing the rollout index, the usage ledger and archived outputs as a session runs.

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
