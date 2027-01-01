---
title: "K3: tools, permissions, sandbox"
tags:
  - cox
  - spec
---

# K3: tools, permissions, sandbox

Status: **ported, without a web client for `web_fetch` and without Windows**. The permission engine with compound
commands, path confinement with the symlink-swap guard, the sandbox on macOS and Linux applied to a real child, the patch engine,
the search engine, the syntax trees and the tools `read`, `write`, `edit`, `apply_patch`, `bash`, `grep`, `glob`,
`todo`, `ask_user`, `tool_search` and `expand` are in the build with the archive's tests. What is left is listed
under [[#Not in K3|Not in K3]].

The exit check of K3 is "archive security and confinement regressions ported and green". They are ported. They
are green on macOS (`mise run check`); the Linux ones run only in CI, in two jobs that pin the sandbox backend
(see [[#How to check|How to check]]).

Tracking issue: [#106](https://github.com/pyrlyn/cox/issues/106). Open parts have their own issues:
[#120](https://github.com/pyrlyn/cox/issues/120) (the HTTP engine; the web client of [[#web_fetch]] is open),
[#126](https://github.com/pyrlyn/cox/issues/126) (Windows),
[#127](https://github.com/pyrlyn/cox/issues/127) (wiring the tools into a session, K5),
[#128](https://github.com/pyrlyn/cox/issues/128) (wrapper flags in the shell classifier),
[#129](https://github.com/pyrlyn/cox/issues/129) (the regex engine of `grep`) and
[#130](https://github.com/pyrlyn/cox/issues/130) (how `bwrap` is found).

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
K4, `mcp_exec` to K5, `workspace_files` to K6, deferred tools, repo map, LSP, worktrees, `send_message` and the
gate runner of autonomous runs to K8.

## Modules

| Module | Depends on | What is in it | Archive source |
|---|---|---|---|
| `:glob` | - | `Glob.compile`, `Glob.matches`: the pattern language of `globset` at its default options | `globset`, as `cox-permission` and `cox-search` used it |
| `:core` | adds `:glob` | `Rule`, the compiled permission engine, the exec matrix; `Gate` decides through it. A question a tool asks goes out as `QuestionAsked` and comes back as `Submission.Answer` | `cox-permission`, and the question path of `cox-core` |
| `:sanitize` | - | `sanitize`, `sanitizeWith`, `scrub`, `REDACTED`, `truncate`, `stripAnsi` | `cox-sanitize`, and `strip_ansi` of `cox-tools` |
| `:patch` | `:protocol` | `V4a.parse`, `V4a.stage`, the `Patch` model | `cox-patch` |
| `:search` | `:glob` | The ignore-aware walk over a `SearchFiles` interface, `Grep` with ripgrep's output shape, `FileFinder` with the fuzzy rank | `cox-search` |
| `:syntax` | - | `SyntaxParser` and `SyntaxNode` as interfaces, outlines over them; on the native targets `TreeSitterParser` over five grammars | `cox-syntax` |
| `:sandbox` | `:protocol` | `confine` over a `PathProbe`; `ConfinedFiles`, the reads and writes that survive a symlink swap; the Seatbelt profile, the bubblewrap argv, the Landlock plan, backend selection; `CommandRunner`, and on macOS and Linux the runner that starts a command on a terminal and stops its process group | `cox-sandbox`, and the run loop of `cox-tools/bash` |
| `:sandbox-testkit` | `:protocol`, `:sandbox` | `FakeTree` (an in-memory tree with symbolic links), `FakeConfinedFiles`, `FakeHost`, `FakeCommandRunner` | the `tempfile` and `swap_fixture` setups of the archive tests |
| `:tools` | `:protocol`, `:sandbox`, `:patch`, `:search`, `:syntax`, `:sanitize` | `ReadTool`, `WriteTool`, `EditTool`, `ApplyPatchTool`, `BashTool`, `GrepTool`, `GlobTool`, `TodoTool`, `AskUserTool`, `ToolSearchTool`, `ExpandTool`, `WebFetchTool` over a `WebClient`; line anchors, unified diffs, the all-or-nothing rewrite of several files, the shell choice and the shell classifier | `cox-tools` |
| `:protocol` | - | adds `SandboxMode`, `LinuxBackend`, `SandboxConfig`, `SandboxPolicy`, the rule lists of `PermissionsConfig`, `Workspace` and `Relay` on `ToolCx`, and the environment allowlist of a child | `cox-protocol` |

`:glob` and `:sandbox-testkit` are new in the module table. The permission engine (in `:core`) and the file search
(`:search`) must read a pattern the same way, and neither may depend on the other, so the matcher sits below both.
`:patch` gains the `:protocol` edge because its failures are the `ToolError` the model reads, as in the archive.
`:sandbox-testkit` holds the doubles apart from `:sandbox`, as `:provider-testkit` does for providers, so every
module with a tool tests against the same tree and the same scripted runner.

## Decisions

### Everything the machine knows comes in as a value

Common code cannot ask which system it runs on, read a file or look at the environment, and the JVM test target
has no POSIX. So every fact about the host is a parameter: the permission engine is given the home directory and
the working directory; `confine` is given a `PathProbe`; backend selection is given a `HostProbe`; the shell
choice is given a lookup; `bash` is given the environment it may pass on. The same logic is then tested on the
JVM and on every native target against doubles, and the platform code that answers those questions for real
(`PosixPathProbe`, `PosixHostProbe`, `PosixConfinedFiles`, `PosixCommandRunner`) stays a few files per system.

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

The exec cell of the matrix lets `on-failure` run a command without asking when a sandbox would hold it. The gate
therefore judges with the mode in effect, not the configured one: `SessionSetup.confines` is false by default, and
then the decision is made as for `danger-full-access`, which asks. Since K5 `openSession` of `:session` sets the
flag, and only on a host where a sandbox backend is found; without one `on-failure` becomes `on-request` and the
session opens with a security notice ([[k5-surfaces|K5]]).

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
JVM too, and the real-filesystem tests of the archive run on the POSIX targets. `grep` and `glob` walk through
the same interface (`SearchConfined`), so the search cannot leave the roots through a link either.

### No `openat` wrapper in the platform libraries

The Kotlin/Native platform libraries do not expose every descriptor-relative call. On Linux none of `openat`,
`mkdirat`, `renameat` and `unlinkat` is there, so they are made through `syscall(2)` with the `SYS_*` numbers of
`platform.linux`: the same kernel calls. On macOS only `openat` is missing. It is rebuilt: the real path of the
directory descriptor (`F_GETPATH`) plus the name is opened with `O_NOFOLLOW_ANY`, which refuses a symbolic link
in any component, and the opened file must be the entry of that name in the descriptor's directory by device and
inode. A rename that races in between fails the open instead of succeeding as `openat` would, and can leave an
empty temp file at the directory's earlier real path, which was inside the roots when it was read. Nothing lands
outside them.

### A command is run in one place

`CommandRunner` in `:sandbox` is the only way a process is started. A tool builds a `ChildCommand` (argv,
directory, the exact environment, an optional Landlock plan) from `Sandbox.command`, and the runner starts it on
a 40x120 terminal as the leader of a new session, hands the output over in chunks, and ends the whole process
group with `SIGTERM`, two seconds of grace and `SIGKILL` on a timeout. The tests of `bash` run against
`FakeCommandRunner` on virtual time on every target, and against the real runner on macOS and Linux.

### C between fork and exec

After `fork` in a process with several threads, only async-signal-safe code may run until `exec`. Kotlin/Native
code allocates and takes the runtime's locks, so the child's side is plain C in a cinterop definition
(`modules/sandbox/src/nativeInterop/cinterop/spawn.def`): stdio onto the terminal, a sweep that closes every
other inherited descriptor, the directory, the signal state, Landlock and the network filter, the session and the
controlling terminal, then `execve` with exactly the environment it was given. A failure at any step is reported
to the parent through a close-on-exec pipe and becomes an I/O error of the call.

Landlock and seccomp are raw system calls with their numbers and structures written out from the kernel headers,
because the Kotlin/Native Linux sysroot ships 4.9 headers and both are newer. No library is involved.

### An interrupt is a cancellation

The archive's `bash` watched a cancellation token and returned a result that said `cancelled`. Here a call is a
coroutine: when it is cancelled, the runner stops the process group (the same `SIGTERM`, grace and `SIGKILL`),
reaps the child, and the cancellation propagates. There is no cancelled result; the session loop records the
interrupt, as it does for every tool since K1. A `background` run is launched in a scope the session owns and
archives its output under the call when it ends.

### web_fetch

`web_fetch` reads one public page as text. It is deferred, so `tool_search` finds it. The tool decides where a request
may go, and a `WebClient` of the machine carries it out.

**Permission.** The archive rated the tool read-only, so it ran without a question. A URL can carry out what the model
has read, so here it is an exec call: a host is asked for unless a rule allows it (`WebFetch(domain:example.com)`, in
the grammar that was there before), and plan mode refuses it. `on-failure` does not skip the question either: that
policy trusts the sandbox, and a fetch never runs in it. The subject the rules see is the URL in one spelling (lower
case, no final dot, no default port), which is also what the client is given. An allow for the session covers that URL.

**Redirects.** A redirect on the same scheme, host and port is followed, at most five times, and so is the step from
http to https. Any other target is reported to the model and not fetched. Reading it takes a new call, which passes the
hooks, the rules and the person again. The rules judge the URL a call names, not each hop on the same site.

**Addresses.** A host must have public addresses only, all of them, on every hop: loopback, private, link-local,
carrier-grade NAT, multicast and reserved blocks are refused, in IPv6 and inside IPv6 too. The metadata services of cloud
machines are in those blocks, or named. An address in the URL is checked the same way. A URL with a user name, a
backslash, a host that is a number in another notation or a name that is not ASCII is refused, not guessed at.

**Limits.** 10 seconds for everything together, `max_bytes` of body (100 KiB by default, 10 MiB at most), counted after
decompression. The request has an `accept` and a `user-agent` header; no cookies and no credentials.

**The text.** HTML is reduced as in the archive. The result is cleaned of escape sequences and hidden characters and
stands between `<untrusted_web_content>` tags, which the tool's description explains; the page cannot write that tag
itself. The tags help the model, they are not a guard: the guards are the ones above. A line range read back with
`expand` comes without them. Text is read as UTF-8.

**The web client.** A check of the address is worth something only when the connection goes to the address that was
checked. So the contract of `WebClient` is that the client connects to an address it is given and never looks the host
up again, follows no redirect and keeps no cookies. The Ktor engines in the build look a host up themselves and take no
address, so no machine has a `WebClient` yet, and a session is not offered the tool until one has. How to build it is
open: a client over the platform's sockets and TLS, libcurl through cinterop, or a local proxy that connects to the
checked address.

### Syntax trees behind an interface

`:syntax` exposes `SyntaxParser` and `SyntaxNode` and writes the outlines and the shell classifier's walk against
them. The five grammars have no package for Kotlin/Native: `scripts/grammars.py` downloads their generated C at
pinned commits, checks each file against a recorded SHA-256, and cinterop compiles them. cinterop exists on the
native targets only, so the real parser, `TreeSitterParser`, does too, and the JVM tests use a hand-built tree.
Without a parser the classifier calls every line an exec call that cannot be split, which asks.

### A glob matcher and a search engine of our own

The archive used `globset`, `ignore`, `grep-searcher` and `nucleo`. None has a maintained Kotlin Multiplatform
port. `:glob` is a small token matcher held to the rows of `globset` 0.4.20's own test table for default options;
a wrong match there is a permission bug. `:search` builds the gitignore rules on it, matches lines with
`kotlin.text.Regex` and ranks paths with a small scorer. The regex engine is the weak part: it is not Rust's
`regex`, it differs between the JVM and Kotlin/Native, and it backtracks
([#129](https://github.com/pyrlyn/cox/issues/129)). `grep` skips a file that holds a NUL byte.

### kotlin-kit is approved and not wired in

`kotlin-kit:process`, `kotlin-kit:fs` and `displayWidth` of `kotlin-kit:icons` were approved for K3
([#125](https://github.com/pyrlyn/cox/issues/125)). None is in the build:

- `process` has no terminal, no session of its own and no streamed output, and those three are what the run loop
  is made of. Everything it would do is in `PosixCommandRunner` already.
- `fs` would add a second way to touch a file beside `ConfinedFiles`. The walk of `grep` and `glob` lists
  directories through `ConfinedFiles`, which every listing must pass anyway.
- `icons` has no JVM target, and every module here has a JVM test target. `truncate` takes the width function as
  a parameter instead; the TUI (K6) passes the real one.

How `pyrlyn/packages` is consumed ([[dependencies|dependencies.md]], section 5) is therefore still not decided
by K3.

### A question is an event, its answer a submission

`ask_user` is the one tool whose input and output is a surface. It reaches the person through `ToolCx.relay`:
the session raises `Event.QuestionAsked`, parks the call and resumes it on `Submission.Answer` with the same
call id, so a driver with nothing but the stream can answer and the rollout keeps both. An answer of `null`
dismisses the question and the call fails; an interrupt withdraws it; an answer nobody waits for is a warning.
A headless run gives the tool a fixed answer, or none, and then every question fails with a message that says
why. The label of the asking subagent (`source`) arrives with subagents in K8.

### Fixtures as trees

The V4A golden corpus is 25 cases, each a patch with the tree before and the tree after. `scripts/
archive_fixtures.py` copies such a corpus whole (`TREE_COPIES`), and `embeddedFixtures` walks a directory and
keys a file by its relative path. The corpus runs against the pure engine with a map as the filesystem, and again
through `ApplyPatchTool`. The 1000-line outline fixture comes the same way.

## Faults found on the way

Each got a failing test first.

| Fault | Where it came from | Test |
|---|---|---|
| A tool name was lower-cased by Unicode rules, so the Kelvin sign matched `k` and a grant for `mcp__kube__*` covered `mcp__Kube__x` | K1 | `onlyAsciiLettersAreFoldedInAToolName` |
| A word boundary used Kotlin's whitespace set, which lacks U+0085 | K1 | `aWordBoundaryIsAnyUnicodeWhiteSpace` |
| A tool was handed an empty root list when `core.workspaceRoots` was empty | K1 | `aSessionWithoutConfiguredRootsIsConfinedToItsWorkingDirectory` |
| `on-failure` with a configured sandbox ran an exec call unasked while nothing confined it | K3, before it was committed | `onFailureAsksWhileNothingConfinesTheCall` |
| `apply_patch` moving a file onto an existing one neither archived what was there nor restored it when a later change failed | K3, before it was committed | `applyPatchMoveOntoAnExistingFileKeepsWhatItHeld` |
| `apply_patch` adding or moving onto a file that is not text replaced it without a word | K3, before it was committed | `applyPatchRefusesToReplaceAFileThatIsNotText` |
| `apply_patch` with two changes to one file (two spellings of its path, or a delete and a move onto it) wrote it twice | K3, before it was committed | `applyPatchRefusesTwoChangesToOneFile` |
| `glob` with a query reported the number of files walked, not of paths matched, and said nothing when none matched | archive | `aQueryCountsOnlyThePathsItMatches`, `aQueryThatMatchesNothingSaysSo` |
| The network filter of the Landlock backend let `socket` and `connect` through when called by their x32 numbers | archive (`seccompiler`) | `landlockFilterCoversTheX32SystemCallNumbers` (Linux) |
| Under the Landlock backend a command could not write to `/dev/null`, so a line with `2>/dev/null` failed; Seatbelt and bubblewrap allow it | archive | `aCommandMayDiscardOutput`, `landlockLetsACommandDiscardOutput` (Linux), `landlockLetsACommandWriteToTheDevicesSeatbeltNames` |

Found and not fixed: a wrapper flag that takes a value hides the wrapped command from the shell classifier
([#128](https://github.com/pyrlyn/cox/issues/128)), as in the archive.

## Where K3 differs from the archive

| Subject | Archive | Here | Why |
|---|---|---|---|
| Failures of `:patch` | `Result<_, ToolError>` | `ToolException` | The convention of every Kotlin module since K1 |
| `truncate` in `:sanitize` | measures width with `unicode-width` | takes the width function as a parameter | No width source with a JVM target; see above |
| Whitespace in `scrub`, anchors and `edit` | Rust `char::is_whitespace` | the same Unicode set, written out once in `:sanitize` | Kotlin's `isWhitespace` differs (U+001C..U+001F, U+0085) |
| Order of staged changes | byte order of the path | UTF-16 order | Differs only for paths with characters above U+FFFF |
| Tokens of `tool_search` | Rust `char::is_alphanumeric` | `isLetterOrDigit` plus letter and other numbers | The same for all text in the Basic Multilingual Plane |
| What `tool_search` found | any tool's `structured.discovered` counts; forgotten when the session is resumed | only the answer of `tool_search` counts; part of the history fold, so a resumed or rewound session keeps it | Another tool's structured output is its own data, and the calls in the history need their schemas |
| Archive ids in `expand` | any case | upper-cased before parsing | The Kotlin `ArchiveId` accepts upper case only |
| The file tools | free functions over `std::fs` | classes constructed with a `ConfinedFiles` | Common code has no filesystem, and the same tool then runs against the in-memory tree |
| Input schemas | derived with `schemars` | written by hand | No derive of that kind in Kotlin; the wording of an input error differs with it |
| `apply_patch` over several files | writes in order, undoes on failure | the same, and a target it replaces is archived and restored too; a repeated target and a target that is not text are refused | The faults above |
| The regex of `grep` | Rust `regex` | `kotlin.text.Regex` | No port; [#129](https://github.com/pyrlyn/cox/issues/129) |
| An interrupted `bash` or `ask_user` | returns a `cancelled` result | the coroutine is cancelled; the loop records it | An interrupt is a coroutine cancellation since K1 |
| A streamed chunk of `bash` | decoded per chunk | the same; the final text is decoded whole | A character split across two chunks shows as U+FFFD on the surface only |
| Descriptors of the parent in a child | close-on-exec only | every inherited descriptor is closed | Nothing of cox may reach a command |
| A kernel without Landlock when the Landlock plan runs | the command ran unconfined | the spawn fails | A guard is never skipped in silence |
| The network test of the sandbox | fetched `example.com` | a listener on `127.0.0.1` | No test reaches outside the machine, and the allowed run proves the listener was reachable |
| `atomic_write_trusted` | writes the docs cache outside every root | not ported | Its only caller is the docs tool (K8) |
| `Relay.ask` | takes the asking subagent as `source` | no `source` yet | There are no subagents before K8 |
| A long `read` | capped at 64 KiB, with a hint to raise the cap | capped at 32 KiB at a line boundary; the last line names the range to read next | A large file costs half as much per call, and the model goes on from where it stopped ([#93](https://github.com/pyrlyn/cox/issues/93)) |
| `web_fetch` | read-only, never asked for; follows redirects to any public host | an exec call, asked for per host; a redirect to another site is a new call | [[#web_fetch]] |
| Addresses `web_fetch` refuses | the ones that are not public are dropped, and the rest is used | one of them refuses the host; more blocks are refused | No public site needs a name that mixes both |
| Tool descriptions | as long as they grew | `read`, `edit` and `bash` at most 600 characters, and all specs a request always carries at most 9,200 bytes (`ToolSpecBudgetTest`) | They are sent with every call |
| A real path of `PATH_MAX` bytes or more on Linux | read in full | refused as an I/O error | `readlink` cannot say a result was cut short, and a cut path must not pass the root check |

Kept as the archive had it, and worth knowing: a run that ends on its own does not signal its process group, so
a background job that stays quiet outlives the call (one that keeps writing is killed after half a second);
Landlock skips a writable path that does not exist; `bwrap` is looked up on `PATH`
([#130](https://github.com/pyrlyn/cox/issues/130)).

### Deferred tools

A deferred tool (`ask_user`, the memory tools, MCP and plugin tools) is not in the request until the model finds it.
`offeredTools` in `:core` builds the list: the core tools by name, then the found ones in the order they were found.
A find therefore appends to the list and moves nothing, and the provider's prompt cache starts over once, which a
notice says. The permission engine judges a found tool like any other.
`context.deferred_tools = false`, which offered everything at once in the archive, is not read yet.

## Libraries

Approved in [#125](https://github.com/pyrlyn/cox/issues/125) and in the build; versions and sources are in
[toolchain.md](../../toolchain.md) and [[dependencies|dependencies.md]]:

| Need | Library |
|---|---|
| Unified diffs and the closest-line hint of `edit` | `io.github.petertrr:kotlin-multiplatform-diff` 1.4.0 |
| SHA-256 of the line anchors | `org.kotlincrypto.hash:sha2` 0.8.0 (the issue named `sha2-256`, which is not the published coordinate) |
| The bash parse tree and outlines | `io.github.tree-sitter:ktreesitter` 0.26.0, native targets only |

## Not in K3

- The `WebClient` of a real machine, which [[#web_fetch]] waits for.
- Windows ([#126](https://github.com/pyrlyn/cox/issues/126)): the `mingwMain` side of `ConfinedFiles` and
  `PathProbe`, a command runner, and with it `bash`, which refuses on Windows as it did in the archive. The
  common guard already knows Windows paths (drive letters, UNC, reserved names) and is tested against a
  Windows-style tree.
- A session with these tools ([#127](https://github.com/pyrlyn/cox/issues/127)) came with K5: `openSession` and
  `builtinTools` of `:session` put them together from the `Machine` of the host.
- The subagent half of the question test (K8).

## How to check

```sh
mise run check
```

Runs the script tests (the fixture and grammar imports among them), `ktlint`, `detekt`, the module graph check
and every module's tests on `jvm` and the host's native target. On a Mac that covers Seatbelt and the runner; the
Linux code is compiled and linked there and never run.

CI runs the Linux side twice (`ci/cue/ci.cue`): the `check` job installs bubblewrap and runs everything, and the
`sandbox-landlock` job removes it and runs the sandbox and tool tests on the Landlock fallback. Each sets
`COX_EXPECT_SANDBOX`, and `picksTheBackendTheJobExpects` fails when the host picks another backend, so a refused
bubblewrap cannot pass as Landlock.
