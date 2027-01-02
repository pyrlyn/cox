---
title: "Dependency approval list"
tags:
  - cox
  - reference
---

# Dependency approval list

**Status: section 2 was approved by Ivan on 2026-12-03, and its K3 rows on 2026-12-04; section 3 is not approved
yet.** No library is added
without approval; the two exceptions are
[pyrlyn/tessera](https://github.com/pyrlyn/tessera) (terminal UI) and [pyrlyn/kwa](https://github.com/pyrlyn/kwa)
(WebAssembly plugins), which are required. A row of section 3 is decided in its milestone's design doc and needs its own approval.

Versions checked on Maven Central on 2026-12-03. A dependency is pinned in a Gradle version catalog
(`gradle/libs.versions.toml`) in the pull request that first uses it, and gets a row in
[toolchain.md](../../toolchain.md).

## 1. Already in the build (K0)

The skeleton cannot exist without these. They are listed so the approval covers them too.

| What | Version | Why |
|---|---|---|
| Kotlin Gradle plugin (`org.jetbrains.kotlin.multiplatform`) | 2.5.0, from the `kotlin` pin in `mise.toml` | The Kotlin Multiplatform build itself, and the Kotlin/Native compiler it downloads |
| `kotlin-test` | follows the plugin | Kotlin's own test API for `commonTest`; ships with Kotlin |
| Gradle `kotlin-dsl` plugin | bundled with Gradle 9.9.3 | Compiles the convention plugins in `build-logic/` |
| Tools from `mise.toml`: JDK (Temurin 25), Gradle, ktlint, detekt, CUE, actionlint, Python, uv | see `mise.toml` | Build, lint, CI generation and scripts; none is linked into cox |
| GitHub Actions: `actions/checkout`, `jdx/mise-action`, `actions/cache` | pinned by commit in [pyrlyn/ci](https://github.com/pyrlyn/ci) | Check out, install the pinned tools, cache downloads |

## 2. Approved

Approved on 2026-12-03. Rows 1 to 3 are in the build (row 1 since K0, rows 2 and 3 since K1). Row 4 is not wired
in yet: it can only be consumed as an included build (section 5), and K1 compares the archive's event snapshots
as JSON trees instead; see [[k1-core-loop|k1-core-loop.md]].

| # | Library | Version | Used by | Why this one |
|---|---|---|---|---|
| 1 | JUnit, through `kotlin-test-junit5` | JUnit 6.1.3 | `jvm` test target of every module | Kotlin's test API needs a test framework on the JVM, so the `jvm` target the plan asks for cannot run a test without it. Test only, never shipped. `kotlin-test-junit5` is chosen by the Kotlin Gradle plugin; the engine and the launcher are pinned in `gradle/libs.versions.toml` |
| 2 | `kotlinx-coroutines-core`, and `kotlinx-coroutines-test` for tests | 1.11.0 | `:core`, then every module that does I/O | Decision D2: the core is a pure reducer driven by one coroutine per session; interrupt and resume are coroutine cancellation. JetBrains' own library, all targets |
| 3 | `kotlinx-serialization-json` and the Kotlin serialization compiler plugin | 1.13.0; the plugin follows Kotlin | `:protocol`, then rollouts, provider wires, `stream-json`, MCP and ACP, and `:target` (reads the output of `docker ps` and `limactl list`) | Every `Submission` and `Event` is written as a JSON line (rollouts) and read back (resume); provider wires, `stream-json`, MCP and ACP are JSON too. JetBrains' own library, all targets |
| 4 | `kotlin-snapshot` from [pyrlyn/packages](https://github.com/pyrlyn/packages) | current `main` | Tests from K1 on | Reads insta's `.snap` format, so the archive's 169 snapshots are reused as they are. No dependencies of its own; targets include `mingwX64` and `jvm` |

Approved on 2026-12-04 for K3 ([#125](https://github.com/pyrlyn/cox/issues/125)). Rows 5 to 7 are in the build.
Row 8 is approved and **not wired in**: K3 turned out not to need it, for the reasons in
[[k3-tools#kotlin-kit is approved and not wired in|k3-tools.md]].

| # | Library | Version | Used by | Why this one |
|---|---|---|---|---|
| 5 | `io.github.petertrr:kotlin-multiplatform-diff` | 1.4.0 | `:patch`, `:tools`, `:render` | The unified diff of `edit`, `write` and `apply_patch` (in `:patch` since K6r, which Review's diff and hunk revert share), the closest-line hint, and the word diff of a replaced line pair. A port of java-diff-utils; every target and `jvm` |
| 6 | `org.kotlincrypto.hash:sha2` | 0.8.0 | `:tools`, `:mcp` | SHA-256 for line anchors, and for the PKCE challenge of an MCP login. The approval named the artifact `sha2-256`; that is the name of the split module the project stopped publishing at 0.2.7 (2023), and `sha2` is the same code at the approved version |
| 7 | `io.github.tree-sitter:ktreesitter` with the bash, rust, typescript (and tsx), python, go and (since K6r) Dockerfile grammars, and their highlight queries | 0.26.0; the grammars at the versions the archive pinned, by commit and file hash in `data/grammars.json`; `camdencheek/tree-sitter-dockerfile` v0.2.0, and `tree-sitter-javascript` v0.23.1 for the queries TypeScript extends | `:syntax`, native targets | The official Kotlin binding of tree-sitter. The grammars are not packaged for Kotlin/Native, so `scripts/grammars.py` fetches their generated C and `highlights.scm` and cinterop compiles the C into the module; the queries are compiled in as strings |
| 8 | `kotlin-kit` from [pyrlyn/packages](https://github.com/pyrlyn/packages): `process`, `fs`, `icons` | - | `process`: `:tools` (native targets, K4), `:mcp` (native targets, K5), `:plugin-host` (native targets, K7u: `git` and `tar` for a plugin install); `fs`: `:store` (K4), `:session` (native targets, K6s: the presence records) | Approved for child processes, file helpers and display width. Not wired in K3: `process` has no terminal, session or streaming, the file walk goes through the confined file access, and `icons` has no `jvm` target. K4 uses `process` for git checkpoints, which want plain pipes, a timeout and an output cap, and nothing more. K5 runs stdio MCP servers through its `spawnPipes` |

### Koog and the provider sidecar

Ivan decided on 2026-12-04 that provider work moves to JetBrains Koog, approved, not forked. Koog has no native
target, so it runs in the JVM sidecar of [[koog-sidecar|koog-sidecar.md]] and nowhere else; nothing below reaches
the `cox` executable.

| Library | Version | Used by | Why this one |
|---|---|---|---|
| `ai.koog:prompt-executor-anthropic-client`, `ai.koog:prompt-executor-openai-client`, `ai.koog:http-client-ktor` (Apache-2.0) | 1.4.0 | `:provider-sidecar-jvm` | The creator's decision: Koog builds the vendor requests, makes the calls and parses the streams. Brings Ktor 3.3.3 client core, kotlin-logging 8, kotlin-reflect and Koog's own modules |
| `io.ktor:ktor-client-java` (Apache-2.0) | 3.3.3 | `:provider-sidecar-jvm` | Koog ships no engine. The JDK's own HTTP client: no native code in the jar. Pinned to the Ktor Koog 1.4.0 was built against, since an engine must match its client core |
| `io.ktor:ktor-client-core` (Apache-2.0) | 3.6.0 | `:provider` (native targets) | K7d: `cox_http` must not follow a redirect past the allow-list check, and the kit's `KtorHttp` always follows. The core the kit's `http-ktor` already brings, at its version, so nothing new is linked; the engine is the kit's |
| `io.github.oshai:kotlin-logging-jvm` (Apache-2.0) | 8.0.01, compile only | `:provider-sidecar-jvm` | Named in the signature of Koog's HTTP client factory; Koog brings it at run time at this version |

## 3. Needed later

Decided at the milestone's design doc; listed now so nothing arrives as a surprise. Preference order, from the
plan: code in `pyrlyn/packages` first, then kotlinx libraries, then third parties.

| Milestone | Need | Candidate | Notes |
|---|---|---|---|
| K1 | Files (rollouts, scenario fixtures) | `kotlin-kit:fs` | Crash-safe writes over POSIX and Win32 through cinterop, no third-party dependency. Alternative: `kotlinx-io` 0.9.3 |
| K2 | HTTP | `pyrlyn-kit:http` with `pyrlyn-kit:http-ktor` | **Approved by Ivan on 2026-12-04 and added**: `KitTransport` in `:provider` (native targets) implements the `HttpTransport` seam over it. Brings the Ktor client 3.6.0 (Darwin, Curl and WinHttp engines) and with it `kotlinx-io`. The kit's `loopback` test server serves the recorded streams in the tests; `:mcp` (K5) also runs it as the OAuth redirect listener. SSE needs no library: the parser is in `:provider` |
| K2 | Credentials | An environment lookup and the OS keyring (Keychain, Secret Service, Credential Manager) | `Credentials` takes both as functions. The environment is a few lines of platform code; the keyring is cinterop per OS or a library, decided with the HTTP engine |
| K3 | Child processes, PTY, the bash parser, diffs, SHA-256, search, display width | section 2, rows 5 to 8 | Approved on 2026-12-04. The search (`:search`) is written here on `:glob` and `kotlin.text.Regex` because no Kotlin Multiplatform port of `ignore`, `grep-searcher` or `nucleo` exists; the process runner is written in `:sandbox` over `platform.posix` and a small C helper |
| K4 | SQLite with FTS5 | `kotlin-kit:db` with `db-room` (macOS, Linux) and `db-native` (Windows) | **Added in K4** for macOS and Linux: SQLDelight 2.4.1 generates the queries, `db-sqldelight` runs them on `db-room` (`androidx.sqlite` with its bundled SQLite; FTS5 confirmed by `PlatformSqliteTest`), and `kotlin-kit:fs` gives the session locks. `db-native` for `mingwX64` comes with Windows parity (#126). Files go through `kotlinx-io` 0.9.3 |
| K5 | Command line | `kotlin-kit:cli` | **Added in K5**: clap 4.6 semantics with byte-identical help, errors, completions and man pages, which is what the archive's `trycmd` fixtures pin. It has no optional option value (`--project [SLUG]`) and no counted flag (`-vv`); `:cli` covers both on the raw line until it does |
| K5 | Config and front matter | `kotlin-kit:toml`, `toml-aot`, `yaml-aot`, `semver` | **Added in K5** (approved by Ivan for this session): `:config` reads files with `toml` and edits them with `toml-aot`, which keeps comments for `cox config set`. The archive's `docs/config.jsonschema` is vendored as the one validator. `yaml-aot` joined in K7c: `:ext` reads the front matter of skills, commands and agents with it. `semver` waits for the milestone that needs it |
| K5 | MCP | rtok-kotlin's MCP code, or the official MCP Kotlin SDK | The plan prefers sharing rtok-kotlin's code; the SDK would bring Ktor server pieces. Decided in the K5 design doc |
| K6 | Terminal UI | tessera | Required. It has no `mingwX64` target yet, so `:tui` builds for macOS and Linux until tessera gains one |
| K6 | Markdown parsing for `:render` | `org.jetbrains:markdown` 0.7.18 | **Added in K6r** (approved for the slice): `:render` walks its GFM tree into the event stream the archive's renderer read from pulldown-cmark, so the rendering rules port as they were. Every target and `jvm`. Its HTML entity converter is not used: entities resolve against its entity table into characters |
| K7 | WebAssembly plugins | kwa | Required. It executes WebAssembly 2.0 without SIMD and has WASI preview 1; the readiness check and the gaps it filed are in [[k7-extensions#kwa readiness (K7a)\|k7-extensions.md]]. Pinned as an included build: kwa has no tag or Maven artifact. **Added in K7b** at `main` `0e1977c` as `pyrlyn.kwa:runtime`, used only by `:plugin-host` on macOS and Linux; the start and call times against the budgets are in [[k7-extensions#Readiness benchmark (K7b)\|k7-extensions.md]] |
| K8 | Token counts | Estimates only, or vendored tokenizer data | The archive used `tiktoken-rs`; there is no maintained Kotlin/Native port. Decided with the K8 bench |
| K10 | Voice input | whisper.cpp | C++ through cinterop, off by default as in the archive |
| K11 | Telemetry | none | OTLP/HTTP is written by hand over the HTTP client, with the JSON encoding; no SDK. See [[k11-telemetry\|k11-telemetry.md]] |

## 4. Not proposed

| What | Why not |
|---|---|
| detekt and ktlint Gradle plugins, or `shared-settings` from pyrlyn/packages | The command-line tools pinned in `mise.toml` do the same job and keep every tool version in one file. `shared-settings` stays an option if cox should lint exactly like the other pyrlyn builds |
| A provider SDK, or an LLM framework other than Koog | D3 as changed on 2026-12-04: Koog is the one framework, in the sidecar only |
| A second WebAssembly engine or terminal toolkit | kwa and tessera are required |
| Kotest, MockK | `kotlin.test`, scripted providers and hand-written fakes are enough |

## 5. How the pyrlyn builds are consumed

Decided by Ivan on 2026-12-04: option 1 below, included builds with pins. tessera, kwa and the packages in
`pyrlyn/packages` are not published anywhere, so Gradle builds them from source:

- `data/shared-builds.json` pins each repository by full commit id and lists the Gradle builds inside it that cox
  includes.
- `settings.gradle.kts` runs `scripts/shared_builds.py fetch`, which checks each repository out at its pin under
  `build/shared/<name>` with git (git verifies the commit), and then calls `includeBuild` for each listed build.
  The same sources are built on every machine and in CI; a checkout with local changes is never overwritten.
- A module depends on `pyrlyn.kit:<module>` through `gradle/libs.versions.toml` (no version: the pin is the
  version), and Gradle substitutes the included project.
- To move a pin, change the commit in `data/shared-builds.json`; nothing else names it.

The options that were weighed:

1. Included builds, with each repository checked out at a commit recorded in one file of this repository. No
   new infrastructure; reproducible through the pins. **Chosen.**
2. Git submodules under `third_party/`, pinned by commit. Self-contained clones; submodule upkeep.
3. Publishing the libraries (GitHub Packages or Maven Central) and depending on versions. The cleanest for
   users, and the most work; still the plan before the first release (K11).
