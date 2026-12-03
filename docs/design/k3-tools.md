# K3: tools, permissions, sandbox

Status: **in progress**. The parts that need no new dependency are ported and tested: the permission engine with
compound commands, path confinement with the symlink-swap guard, the sandbox profiles, the patch engine, text
sanitizing and the tools that need neither a diff nor a process. The rest waits for the decisions listed under
[What waits for a decision](#what-waits-for-a-decision). The exit check of K3 ("archive security and confinement
regressions ported and green") is met for the permission and confinement regressions and **not** for the ones
that need a running shell or sandbox, so K4 does not start.

Tracking issue: [#106](https://github.com/pyrlyn/cox/issues/106). What is left open has its own issues:
[#125](https://github.com/pyrlyn/cox/issues/125) (the library decisions and the tools behind them),
[#126](https://github.com/pyrlyn/cox/issues/126) (the Windows side of the confined file access) and
[#127](https://github.com/pyrlyn/cox/issues/127) (wiring the tools into a session, K5).

## What the archive had

Seven crates, 22,300 lines of Rust with their tests (commit `1e4aa23`):

| Crate | Lines | What it did | Outside dependencies |
|---|---|---|---|
| `cox-permission` | 1,341 | The `Tool(subject)` rule grammar, the allow/ask/deny engine, the approval-policy by sandbox-mode matrix | `globset` |
| `cox-sandbox` | 2,202 | `confine` (the one path guard), opens and writes that survive a symlink swap, the Seatbelt profile, the bubblewrap argv, Landlock and seccomp | `nix`, `landlock`, `seccompiler` |
| `cox-patch` | 826 | The V4A patch engine: parse and stage, no filesystem | none |
| `cox-sanitize` | 344 | Terminal-safe text and the redaction of secrets | `unicode-width` |
| `cox-search` | 453 | Ignore-aware walk, regex search with ripgrep's output shape, fuzzy rank | `ignore`, `grep-regex`, `grep-searcher`, `globset`, `nucleo` |
| `cox-syntax` | 428 | tree-sitter outlines and the bash parse tree | `tree-sitter` and five grammars |
| `cox-tools` | 17,519 | 30 tools and helpers: `read`, `edit`, `write`, `apply_patch`, `bash`, `grep`, `glob`, `todo`, `ask_user`, `tool_search`, `expand`, `web_fetch`, and the later ones (LSP, memory, docs, repo map, worktrees, checkpoints, `mcp_exec`) | `similar`, `sha2`, `zstd`, `schemars`, `nix` |

K3 covers the core tools, the permission engine, compound commands, path confinement and the sandbox. The later
tools of `cox-tools` belong to the milestones that own their subject: checkpoints, `expand`'s store and memory to
K4, `mcp_exec` to K5, deferred tools, repo map, LSP, worktrees and `send_message` to K8.

## Modules

| Module | Depends on | What is in it now | Archive source |
|---|---|---|---|
| `:glob` | - | `Glob.compile`, `Glob.matches`: the pattern language of `globset` at its default options | `globset`, as `cox-permission` and `cox-search` used it |
| `:core` | adds `:glob` | `Rule`, the compiled permission engine, the exec matrix; `Gate` decides through it. A question a tool asks goes out as `QuestionAsked` and comes back as `Submission.Answer` | `cox-permission`, and the question path of `cox-core` |
| `:sanitize` | - | `sanitize`, `sanitizeWith`, `scrub`, `REDACTED` | `cox-sanitize` without `truncate` |
| `:patch` | `:protocol` | `V4a.parse`, `V4a.stage`, the `Patch` model | `cox-patch` |
| `:sandbox` | `:protocol` | `confine` over a `PathProbe`, the policy-to-paths translation, the Seatbelt profile, the bubblewrap argv, backend selection; `ConfinedFiles`, the reads and writes that survive a symlink swap, with the macOS and Linux side over `platform.posix` | `cox-sandbox` without running a command, Landlock and seccomp |
| `:sandbox-testkit` | `:protocol`, `:sandbox` | `FakeTree` (an in-memory tree with symbolic links), `FakeConfinedFiles`, `FakeHost` | the `tempfile` and `swap_fixture` setups of the archive tests |
| `:tools` | `:protocol`, `:sandbox` | `TodoTool`, `ToolSearchTool`, `ExpandTool`, `WriteTool`, `AskUserTool`, the all-or-nothing rewrite of several files, the shell choice | `cox-tools`: `todo`, `tool_search`, `expand`, `write`, `ask_user`, `bash/shell` |
| `:protocol` | - | adds `SandboxMode`, `LinuxBackend`, `SandboxConfig`, `SandboxPolicy`, the rule lists of `PermissionsConfig`, and `Workspace` and `Relay` on `ToolCx` | `cox-protocol` |

`:glob` and `:sandbox-testkit` are new in the module table. The permission engine (in `:core`) and the file search
(`:search`) must read a pattern the same way, and neither may depend on the other, so the matcher sits below both.
`:patch` gains the `:protocol` edge because its failures are the `ToolError` the model reads, as in the archive.
`:sandbox-testkit` holds the filesystem doubles apart from `:sandbox`, as `:provider-testkit` does for providers,
so every module with a file tool tests against the same tree.

## Decisions

### Everything the machine knows comes in as a value

Common code cannot ask which system it runs on, read a file or look at the environment, and the JVM test target
has no POSIX. So every fact about the host is a parameter: the permission engine is given the home directory and
the working directory; `confine` is given a `PathProbe` (the real path of an existing path, whether a path exists,
the home directory); backend selection is given the host kind and whether bubblewrap and Landlock work; the shell
choice is given a lookup. The same logic is then tested on the JVM and on every native target against an
in-memory tree with symbolic links, and the platform code that will answer those questions for real stays a few
functions per system.

### One decision path

K1 shipped the part of the decision that needs no rule: modes, session grants, the risk default. K3 does not put
a second engine beside it. The rules compile once per session from `permissions.allow`, `ask` and `deny`, and a
rule that does not parse is a configuration error when the session starts, never a guard that is skipped in
silence. The order of the decision is the archive's:

1. a deny rule that matches the line or any one of its commands;
2. for a read-only call, a read-path deny rule that covers a path the command names (`cat ~/.ssh/id_rsa` is
   denied by `Read(~/.ssh/**)`, relative and `..` forms included);
3. a cloud agent call, which always asks unless an exact allow rule names the repository;
4. `bypass` mode allows; `plan` mode allows read-only calls and denies the rest;
5. an allow rule that covers the whole line, or every command of a split line that is not opaque;
6. an ask rule;
7. a session grant;
8. the `untrusted` policy;
9. the risk, with the exec cell of the approval-policy by sandbox-mode matrix;
10. the `never` policy turns a remaining question into a denial.

### A sandbox nobody applies confines nothing

The exec cell of the matrix lets `on-failure` run a command without asking when a sandbox would hold it. No tool
runs a command under a sandbox yet, so the gate judges with the mode in effect, not the configured one:
`SessionSetup.confines` is false until the tools of a session really confine an exec call, and until then the
decision is made as for `danger-full-access`, which asks. Whoever assembles a session (K5) sets it together with
the tool that does the confining.

### A call is told its workspace

`ToolCx` carries a `Workspace`: the working directory, the roots a path may be read under, the roots a call may
change, and the sandbox policy. The archive passed the same four as separate fields. With no configured root the
roots are the working directory, never an empty list, which a path guard would read as no root at all.

### File access is an interface, the guard is not

A file tool never opens a path. It is constructed with a `ConfinedFiles` and calls `confine`, `read`, `write` and
`stage` on it. `confine` is common code over a `PathProbe`, the same on every target. The opens behind `read` and
`write` are platform code: on macOS and Linux the leaf is opened without following a symbolic link, the real path
of the opened descriptor is checked against the roots, and a write goes through a checked directory descriptor
(`openat`, `mkdirat`, `renameat`), so a component swapped for a link after `confine` cannot redirect either.
`FakeConfinedFiles` refuses the same cases over an in-memory tree, so the swap tests of every file tool run on the
JVM too, and the real-filesystem tests of the archive run on the POSIX targets.

### No `openat` wrapper in the platform libraries

The Kotlin/Native platform libraries do not expose every descriptor-relative call, and adding a cinterop
definition is a build change K3 did not need. On Linux none of `openat`, `mkdirat`, `renameat` and `unlinkat` is
there, so they are made through `syscall(2)` with the `SYS_*` numbers of `platform.linux`: the same kernel calls.
On macOS only `openat` is missing. It is rebuilt: the real path of the directory descriptor (`F_GETPATH`) plus
the name is opened with `O_NOFOLLOW_ANY`, which refuses a symbolic link in any component, and the opened file
must be the entry of that name in the descriptor's directory by device and inode. A rename that races in between
fails the open instead of succeeding as `openat` would, and can leave an empty temp file at the directory's
earlier real path, which was inside the roots when it was read. Nothing lands outside them.

The Linux side is compiled on every host and its tests run in CI on the Linux runner, not on a Mac.

### A question is an event, its answer a submission

`ask_user` is the one tool whose input and output is a surface. It reaches the person through `ToolCx.relay`:
the session raises `Event.QuestionAsked`, parks the call and resumes it on `Submission.Answer` with the same
call id, so a driver with nothing but the stream can answer and the rollout keeps both. An answer of `null`
dismisses the question and the call fails; an interrupt withdraws it; an answer nobody waits for is a warning.
A headless run gives the tool a fixed answer, or none, and then every question fails with a message that says
why. The label of the asking subagent (`source`) arrives with subagents in K8.

### A glob matcher of our own

The archive used `globset`. There is no maintained Kotlin Multiplatform library with those semantics, a regular
expression translation would behave differently on the JVM and on Kotlin/Native (their regex engines differ), and
a wrong match here is a permission bug. `:glob` is therefore a small token matcher written for this project and
held to the rows of `globset` 0.4.20's own test table for default options.

### Fixtures as trees

The V4A golden corpus is 25 cases, each a patch with the tree before and the tree after. `scripts/
archive_fixtures.py` copies such a corpus whole (`TREE_COPIES`), and `embeddedFixtures` now walks a directory and
keys a file by its relative path, so the corpus runs against the pure engine with a map as the filesystem.

## Faults found on the way

Each got a failing test first.

| Fault | Where it came from | Test |
|---|---|---|
| A tool name was lower-cased by Unicode rules, so the Kelvin sign matched `k` and a grant for `mcp__kube__*` covered `mcp__Kube__x` | K1 | `onlyAsciiLettersAreFoldedInAToolName` |
| A word boundary used Kotlin's whitespace set, which lacks U+0085 | K1 | `aWordBoundaryIsAnyUnicodeWhiteSpace` |
| A tool was handed an empty root list when `core.workspaceRoots` was empty | K1 | `aSessionWithoutConfiguredRootsIsConfinedToItsWorkingDirectory` |
| `on-failure` with a configured sandbox ran an exec call unasked while nothing confined it | K3, before it was committed | `onFailureAsksWhileNothingConfinesTheCall` |

## Where K3 differs from the archive

| Subject | Archive | Here | Why |
|---|---|---|---|
| Failures of `:patch` | `Result<_, ToolError>` | `ToolException` | The convention of every Kotlin module since K1 |
| `truncate` in `:sanitize` | cut by terminal column width | not ported | Needs a display-width source; see below |
| Whitespace in `scrub` | Rust `char::is_whitespace` | the same Unicode set, written out | Kotlin's `isWhitespace` differs (U+001C..U+001F, U+0085) and a secret scanner must stop where a reader sees a gap |
| Order of staged changes | byte order of the path | UTF-16 order | Differs only for paths with characters above U+FFFF |
| Tokens of `tool_search` | Rust `char::is_alphanumeric` | `isLetterOrDigit` plus letter and other numbers | The same for all text in the Basic Multilingual Plane |
| Archive ids in `expand` | any case | upper-cased before parsing | The Kotlin `ArchiveId` accepts upper case only |
| The file tools | free functions over `std::fs` | classes constructed with a `ConfinedFiles` | Common code has no filesystem, and the same tool then runs against the in-memory tree |
| `atomic_write_trusted` | writes the docs cache outside every root | not ported | Its only caller is the docs tool (K8) |
| Cancelling `ask_user` | the tool watches a cancellation token and returns `Cancelled` | the call is a coroutine and is cancelled; the loop records `cancelled` | An interrupt is a coroutine cancellation since K1 |
| `Relay.ask` | takes the asking subagent as `source` | no `source` yet | There are no subagents before K8 |
| A real path of `PATH_MAX` bytes or more on Linux | read in full | refused as an I/O error | `readlink` cannot say a result was cut short, and a cut path must not pass the root check |

## What waits for a decision

No dependency is added without approval; the decisions are collected in
[#125](https://github.com/pyrlyn/cox/issues/125). Versions were read from Maven Central
(`https://repo1.maven.org/maven2/<group>/<artifact>/maven-metadata.xml`) on 2026-12-03; the published targets
were read from the directory listing of the group.

| Need | Blocks | Candidate | Alternative |
|---|---|---|---|
| Unified diffs and the closest-line ratio | `edit`, `write`, `apply_patch` (their `diff` output and the "closest lines" hint) | `io.github.petertrr:kotlin-multiplatform-diff` 1.4.0 (2026-09-20; `macosArm64`, `linuxX64`, `mingwX64`, `jvm`) | A Myers diff of our own, about 150 lines |
| SHA-256 | `read` and `edit` line anchors (`N:abc→line`) | `org.kotlincrypto.hash:sha2-256` 0.8.0 (2025-09-19; all targets) | A SHA-256 of our own, about 80 lines, checked against the FIPS 180-4 vectors |
| The bash parse tree and outlines | `bash` risk classification and command splitting, `read` in outline mode | `io.github.tree-sitter:ktreesitter` 0.26.0 (2026-11-19; `macosArm64`, `linuxX64`, `mingwX64`, `jvm`), the official Kotlin binding, with the five grammars built from their C sources | Our own cinterop over vendored tree-sitter C, as rtok-kotlin does |
| Child processes | `bash`, running a sandbox, the sandbox tests of the archive | `kotlin-kit:process` (capped output, deadline, kills the tree) plus a PTY (`forkpty`, ConPTY) written in `:sandbox` | Everything in `:sandbox` over `platform.posix` and `platform.windows` |
| Reading and listing files | `read`, `glob`, `grep`, every file tool on Windows | `platform.posix` in `:sandbox` for the confined open and write (no dependency); a directory walk from `kotlin-kit:fs` or `kotlinx-io` 0.9.3 | The walk over `platform.posix` too |
| Ignore-aware walk, regex search, fuzzy rank | `grep`, `glob` | Our own gitignore matcher on `:glob`, `kotlin.text.Regex`, and a small scorer | none found: there is no Kotlin Multiplatform port of `ignore`, `grep-searcher` or `nucleo` |
| Terminal display width | `truncate` in `:sanitize` (first used by the TUI in K6) | `displayWidth` of `kotlin-kit:icons` | A width table generated by a script from the Unicode data files |
| How `pyrlyn/packages` is consumed | every `kotlin-kit` row above | see [dependencies.md](dependencies.md), section 5 | |

Two notes on the regex search: `kotlin.text.Regex` is a different engine on the JVM and on Kotlin/Native, and
neither is Rust's `regex`, so "ripgrep-equivalent" would hold for common patterns only; the alternative is to run
`rg` when it is installed and fall back otherwise. That is a product decision, not only a dependency.

## Not in K3 yet

- Running a command: the PTY, the process tree, Seatbelt and bubblewrap applied to a real child, Landlock and
  seccomp. The profile, the argv and the Landlock plan are built and tested; nothing executes them.
- The Windows side of `ConfinedFiles` and `PathProbe` (`mingwMain`). The common guard already knows Windows
  paths (drive letters, UNC, reserved names) and is tested against a Windows-style tree.
- `read`, `edit`, `apply_patch`, `grep`, `glob`, `bash`, `web_fetch`: each waits for a row of the table above
  (`web_fetch` for the HTTP engine of K2).
- The archive tests that need a shell or a running sandbox, and the subagent half of the question test (K8).
- Nobody constructs the real tools yet: `WriteTool(PosixConfinedFiles)` and `AskUserTool` are wired into a
  session by the session assembly of K5.

## How to check

```sh
mise run check
```

Runs the script tests (the fixture import among them), `ktlint`, `detekt`, the module graph check and every
module's tests on `jvm` and the host's native target.
