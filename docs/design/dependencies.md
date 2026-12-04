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
| GitHub Actions: `actions/checkout`, `jdx/mise-action`, `actions/cache` | pinned by commit in `ci/ci.cue` | Check out, install the pinned tools, cache downloads |

## 2. Approved

Approved on 2026-12-03. Rows 1 to 3 are in the build (row 1 since K0, rows 2 and 3 since K1). Row 4 is not wired
in yet: it can only be consumed as an included build (section 5), and K1 compares the archive's event snapshots
as JSON trees instead; see [k1-core-loop.md](k1-core-loop.md).

| # | Library | Version | Used by | Why this one |
|---|---|---|---|---|
| 1 | JUnit, through `kotlin-test-junit5` | JUnit 6.1.3 | `jvm` test target of every module | Kotlin's test API needs a test framework on the JVM, so the `jvm` target the plan asks for cannot run a test without it. Test only, never shipped. `kotlin-test-junit5` is chosen by the Kotlin Gradle plugin; the engine and the launcher are pinned in `gradle/libs.versions.toml` |
| 2 | `kotlinx-coroutines-core`, and `kotlinx-coroutines-test` for tests | 1.11.0 | `:core`, then every module that does I/O | Decision D2: the core is a pure reducer driven by one coroutine per session; interrupt and resume are coroutine cancellation. JetBrains' own library, all targets |
| 3 | `kotlinx-serialization-json` and the Kotlin serialization compiler plugin | 1.13.0; the plugin follows Kotlin | `:protocol`, then rollouts, provider wires, `stream-json`, MCP and ACP | Every `Submission` and `Event` is written as a JSON line (rollouts) and read back (resume); provider wires, `stream-json`, MCP and ACP are JSON too. JetBrains' own library, all targets |
| 4 | `kotlin-snapshot` from [pyrlyn/packages](https://github.com/pyrlyn/packages) | current `main` | Tests from K1 on | Reads insta's `.snap` format, so the archive's 169 snapshots are reused as they are. No dependencies of its own; targets include `mingwX64` and `jvm` |

Approved on 2026-12-04 for K3 ([#125](https://github.com/pyrlyn/cox/issues/125)). Rows 5 to 7 are in the build.
Row 8 is approved and **not wired in**: K3 turned out not to need it, for the reasons in
[k3-tools.md](k3-tools.md#kotlin-kit-is-approved-and-not-wired-in).

| # | Library | Version | Used by | Why this one |
|---|---|---|---|---|
| 5 | `io.github.petertrr:kotlin-multiplatform-diff` | 1.4.0 | `:tools` | The unified diff of `edit`, `write` and `apply_patch` and the closest-line hint. A port of java-diff-utils; every target and `jvm` |
| 6 | `org.kotlincrypto.hash:sha2` | 0.8.0 | `:tools` | SHA-256 for line anchors. The approval named the artifact `sha2-256`; that is the name of the split module the project stopped publishing at 0.2.7 (2023), and `sha2` is the same code at the approved version |
| 7 | `io.github.tree-sitter:ktreesitter` with the bash, rust, typescript (and tsx), python and go grammars | 0.26.0; the grammars at the versions the archive pinned, by commit and file hash in `data/grammars.json` | `:syntax`, native targets | The official Kotlin binding of tree-sitter. The grammars are not packaged for Kotlin/Native, so `scripts/grammars.py` fetches their generated C and cinterop compiles it into the module |
| 8 | `kotlin-kit` from [pyrlyn/packages](https://github.com/pyrlyn/packages): `process`, `fs`, `icons` | - | nothing yet | Approved for child processes, file helpers and display width. Not wired in K3: `process` has no terminal, session or streaming, the file walk goes through the confined file access, and `icons` has no `jvm` target |

## 3. Needed later

Decided at the milestone's design doc; listed now so nothing arrives as a surprise. Preference order, from the
plan: code in `pyrlyn/packages` first, then kotlinx libraries, then third parties.

| Milestone | Need | Candidate | Notes |
|---|---|---|---|
| K1 | Files (rollouts, scenario fixtures) | `kotlin-kit:fs` | Crash-safe writes over POSIX and Win32 through cinterop, no third-party dependency. Alternative: `kotlinx-io` 0.9.3 |
| K2 | HTTP | `kotlin-kit:http` with `kotlin-kit:http-ktor` | Brings the Ktor client 3.6.2 (Darwin, Curl and WinHttp engines) and with it `kotlinx-io`; the Curl engine needs libcurl on Linux. **Not added in K2 and waiting for approval**: the wires are built and tested against the `HttpTransport` seam ([k2-providers.md](k2-providers.md)), and one class implementing it is all that is missing for a real call. SSE needs no library: the parser is in `:provider` |
| K2 | Credentials | An environment lookup and the OS keyring (Keychain, Secret Service, Credential Manager) | `Credentials` takes both as functions. The environment is a few lines of platform code; the keyring is cinterop per OS or a library, decided with the HTTP engine |
| K3 | Child processes, PTY, the bash parser, diffs, SHA-256, search, display width | section 2, rows 5 to 8 | Approved on 2026-12-04. The search (`:search`) is written here on `:glob` and `kotlin.text.Regex` because no Kotlin Multiplatform port of `ignore`, `grep-searcher` or `nucleo` exists; the process runner is written in `:sandbox` over `platform.posix` and a small C helper |
| K4 | SQLite with FTS5 | `kotlin-kit:db` with `db-room` (macOS, Linux) and `db-native` (Windows) | `db-room` brings `androidx.sqlite` with bundled SQLite; `db-native` builds SQLite with Conan for `mingwX64`. FTS5 support has to be confirmed in both before K4 starts |
| K5 | Command line | `kotlin-kit:cli` | clap 4.6 semantics with byte-identical help, errors, completions and man pages, which is what the archive's `trycmd` fixtures pin |
| K5 | Config and front matter | `kotlin-kit:toml`, `toml-aot`, `yaml-aot`, `semver` | `toml` builds on `kotlinx-serialization-json` (row 3); `toml-aot` keeps comments for `cox config set` |
| K5 | MCP | rtok-kotlin's MCP code, or the official MCP Kotlin SDK | The plan prefers sharing rtok-kotlin's code; the SDK would bring Ktor server pieces. Decided in the K5 design doc |
| K6 | Terminal UI | tessera | Required. It has no `mingwX64` target yet, so `:tui` builds for macOS and Linux until tessera gains one |
| K6 | Markdown parsing for `:render` | `org.jetbrains:markdown` 0.7.18 | JetBrains' multiplatform parser. Alternative: a small parser of our own for the subset the archive rendered |
| K7 | WebAssembly plugins | kwa | Required. It decodes and validates but does not execute yet; K7 opens with a readiness check |
| K8 | Token counts | Estimates only, or vendored tokenizer data | The archive used `tiktoken-rs`; there is no maintained Kotlin/Native port. Decided with the K8 bench |
| K10 | Voice input | whisper.cpp | C++ through cinterop, off by default as in the archive |
| K11 | Telemetry | none | OTLP/HTTP is written by hand over the HTTP client; no SDK |

## 4. Not proposed

| What | Why not |
|---|---|
| detekt and ktlint Gradle plugins, or `shared-settings` from pyrlyn/packages | The command-line tools pinned in `mise.toml` do the same job and keep every tool version in one file. `shared-settings` stays an option if cox should lint exactly like the other pyrlyn builds |
| An LLM framework or a provider SDK | Decision D3: cox keeps its own thin provider layer |
| A second WebAssembly engine or terminal toolkit | kwa and tessera are required |
| Kotest, MockK | `kotlin.test`, scripted providers and hand-written fakes are enough |

## 5. Open question: how the pyrlyn builds are consumed

tessera, kwa and the packages in `pyrlyn/packages` are not published anywhere; `pyrlyn/packages` is consumed as a
Gradle included build found in a `packages/` directory above the project. For cox that means CI has to check
those repositories out too. Options:

1. Included builds found above the project, as the other pyrlyn builds do, with CI checking each repository out
   at a commit recorded in one file of this repository. No new infrastructure; reproducible through the pins.
2. Git submodules under `third_party/`, pinned by commit. Self-contained clones; submodule upkeep.
3. Publishing the libraries (GitHub Packages or Maven Central) and depending on versions. The cleanest for
   users, and the most work.

Recommendation: option 1 now, option 3 before the first release (K11).
