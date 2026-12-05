# Toolchain

Programs and packages cox actually uses. A tool or package gets a row in the pull request that starts using
it; versions live in `mise.toml` and are repeated here only to say what was current.

## Programs

| Program | How to install | Why here | Source |
| --- | --- | --- | --- |
| JDK 25 (Temurin) | mise | Runs Gradle and the Kotlin compiler, and the provider sidecar (`cox-provider-sidecar.jar`) on the machine that builds it; never shipped | https://github.com/adoptium/temurin-build |
| Kotlin 2.5.0 | mise pins the version; the Kotlin Gradle plugin downloads the Kotlin/Native compiler into `~/.konan` | Compiles every module to native code | https://github.com/JetBrains/kotlin |
| Gradle 9.9.3 | The committed wrapper (`./gradlew`); mise holds the pin and regenerates the wrapper | Build and test runner | https://github.com/gradle/gradle |
| ktlint 1.8.0 | mise | Formatting check in `./gradlew check` | https://github.com/ktlint/ktlint |
| detekt 1.23.8 | mise (GitHub release) | Static analysis in `./gradlew check`, `MagicNumber` on | https://github.com/detekt/detekt |
| CUE 0.18.0 | mise | Generates the CI workflows from `ci/*.cue` | https://github.com/cue-lang/cue |
| actionlint 1.7.12 | mise | Lints the generated workflows in `mise run ci:check` | https://github.com/rhysd/actionlint |
| Python 3.15.2 | mise | Runs `scripts/`; standard library only | https://github.com/python/cpython |
| uv 0.13.9 | mise | Runs the Python scripts and their tests | https://github.com/astral-sh/uv |
| Rust 1.99.0 with `wasm32-unknown-unknown` | mise (rustup, minimal profile) | `mise run fixtures:plugins` builds the archive's Rust plugins with it; checking the committed binaries does not need it | https://github.com/rust-lang/rust |
| Go 1.27.2 | mise | The GOROOT TinyGo builds the Go plugin against | https://github.com/golang/go |
| TinyGo 0.43.0 | mise | `mise run fixtures:plugins` builds the archive's Go plugin with it (`-target wasip1 -buildmode=c-shared`) | https://github.com/tinygo-org/tinygo |
| wasm-tools 1.263.0 | mise | Turns the archive's WAT plugin fixture into a binary and drops the Rust plugins' name sections in `scripts/plugin_fixtures.py` | https://github.com/bytecodealliance/wasm-tools |
| git | System package (any recent version) | `scripts/shared_builds.py` checks the pinned pyrlyn builds out with it; at run time, checkpoints snapshot the workspace with it (without git a session runs with checkpoints off) | https://github.com/git/git |

## Packages

### Gradle

| Package | Where | Source | Why here |
| --- | --- | --- | --- |
| `org.jetbrains.kotlin.multiplatform` 2.5.0 (plugin) | local | https://github.com/JetBrains/kotlin | Kotlin/Native targets and the build and test tasks |
| `kotlin-test` (version follows the plugin) | local | https://github.com/JetBrains/kotlin/tree/master/libraries/kotlin.test | Unit tests |
| `kotlin-test-junit5` (version follows the plugin) | local | https://github.com/JetBrains/kotlin/tree/master/libraries/kotlin.test | Runs `kotlin-test` on the JVM test target |
| `org.junit.jupiter:junit-jupiter-engine` 6.1.3 | local | https://github.com/junit-team/junit-framework | Test engine of the JVM test target; test only |
| `org.junit.platform:junit-platform-launcher` 6.1.3 | local | https://github.com/junit-team/junit-framework | Lets Gradle start the engine; test only |
| `org.jetbrains.kotlinx:kotlinx-coroutines-core` 1.11.0 | local | https://github.com/Kotlin/kotlinx.coroutines | The session loop: provider streams as flows, interrupt as cancellation |
| `org.jetbrains.kotlinx:kotlinx-coroutines-test` 1.11.0 | local | https://github.com/Kotlin/kotlinx.coroutines | Virtual time in the loop's tests; test only |
| `org.jetbrains.kotlinx:kotlinx-serialization-json` 1.13.0 | local | https://github.com/Kotlin/kotlinx.serialization | The wire contract and the rollout as JSON |
| `io.github.petertrr:kotlin-multiplatform-diff` 1.4.0 | local | https://github.com/petertrr/kotlin-multiplatform-diff | The diff an edit shows, the closest-line hint, Review's hunks and the word diff of a replaced line; the archive used `similar` |
| `org.kotlincrypto.hash:sha2` 0.8.0 | local | https://github.com/KotlinCrypto/hash | SHA-256 for the line anchors of `read` and `edit`, and the PKCE challenge of an MCP login |
| `io.github.tree-sitter:ktreesitter` 0.26.0 | local | https://github.com/tree-sitter/kotlin-tree-sitter | The tree-sitter runtime and its Kotlin API for `:syntax`: parse trees and highlight queries; native targets only |
| `org.jetbrains:markdown` 0.7.18 | local | https://github.com/JetBrains/markdown | The GFM parser `:render` reads replies with; the archive used `pulldown-cmark` |
| `org.jetbrains.kotlinx:kotlinx-io-core` 0.9.3 | local | https://github.com/Kotlin/kotlinx-io | The store's files: rollouts, archived outputs, the lock holder, on JVM, POSIX and Windows; MCP discovery reads `.mcp.json` and `~/.claude.json` with it, and the MCP stdio framing buffers with it; `:ext` reads instruction, skill, command and agent files with it |
| `app.cash.sqldelight` 2.4.1 (plugin), `sqlite-3-38-dialect` | local | https://github.com/sqldelight/sqldelight | The store's schema (the migrations) and its queries, checked at build time and generated as typed Kotlin |
| `app.cash.sqldelight:sqlite-driver` 2.4.1 | local | https://github.com/sqldelight/sqldelight | The JDBC SQLite of the JVM test target, with FTS5; test bed only |
| `org.jetbrains.kotlin.plugin.serialization` (version follows the Kotlin plugin) | local | https://github.com/Kotlin/kotlinx.serialization | Generates the serializers of `@Serializable` types |
| `ai.koog:prompt-executor-anthropic-client`, `ai.koog:prompt-executor-openai-client`, `ai.koog:http-client-ktor` 1.4.0 | local | https://github.com/JetBrains/koog | The provider sidecar's engine: requests, calls and stream parsing (`:provider-sidecar-jvm` only) |
| `io.ktor:ktor-client-java` 3.3.3 | local | https://github.com/ktorio/ktor | The HTTP engine under Koog in the sidecar, at Koog's Ktor version |
| `io.ktor:ktor-client-core` 3.6.0 | local | https://github.com/ktorio/ktor | `cox_http`'s client that never follows a redirect (`NoRedirectHttp` in `:provider`, native targets); the same Ktor the kit's `http-ktor` brings, on the engine it links in |
| `io.github.oshai:kotlin-logging-jvm` 8.0.01 (compile only) | local | https://github.com/oshai/kotlin-logging | Named in Koog's HTTP client factory; Koog brings it at run time |
| `org.jetbrains.kotlin.jvm` (version follows Kotlin), Gradle `application` | local | https://github.com/JetBrains/kotlin | The `cox.jvm-app` convention: the sidecar's JVM build and its runnable jar |
| `kotlin-dsl` (bundled with Gradle) | local | https://github.com/gradle/gradle | Compiles the convention plugins in `build-logic/` |

### Builds included from source

The pyrlyn libraries are not published, so `settings.gradle.kts` has `scripts/shared_builds.py` check each
repository out at the commit pinned in `data/shared-builds.json` under `build/shared/`, and includes the builds
listed there (`docs/design/dependencies.md`, section 5). The commit is the version.

| Package | Where | Source | Why here |
| --- | --- | --- | --- |
| `pyrlyn.kit:http`, `pyrlyn.kit:http-ktor` (`pyrlyn/packages` 97f3980) | local | https://github.com/pyrlyn/packages/tree/main/pyrlyn-kit | The HTTP client behind `KitTransport`; brings the Ktor client 3.6.0 with its Darwin, Curl and WinHttp engines; native targets only |
| `pyrlyn.kit:loopback` (same pin) | local | https://github.com/pyrlyn/packages/tree/main/pyrlyn-kit | A local HTTP/1.1 server: serves the recorded streams to the real engine in tests, and is the OAuth redirect listener of an MCP login on 127.0.0.1; native targets only |
| `pyrlyn.kit:db-sqldelight`, `pyrlyn.kit:db-room` (same pin) | local | https://github.com/pyrlyn/packages/tree/main/pyrlyn-kit | The store's SQLite on macOS and Linux: the SQLDelight driver over androidx.sqlite with its bundled SQLite and FTS5, so no system `libsqlite3` is linked |
| `pyrlyn.kit:process` (same pin) | local | https://github.com/pyrlyn/packages/tree/main/pyrlyn-kit | Runs git for checkpoints on plain pipes with a timeout and an output cap, stdio MCP servers and the `:serve` workers on piped stdin, stdout and stderr, the browser opener, and the `git` and `tar` of a plugin install in `:plugin-host`, and gives `:cli` the process environment; native targets only |
| `pyrlyn.kit:fs` (same pin) | local | https://github.com/pyrlyn/packages/tree/main/pyrlyn-kit | The OS lock on an open file (`flock`, `LockFileEx`) behind the session locks and the `:serve` singleton; scratch directories in the `:serve` tests; the whole-file replace of a theme the editor saves in `:render` and of a session's presence record in `:session`; native targets only |
| `pyrlyn.kit:toml`, `pyrlyn.kit:toml-aot` (same pin) | local | https://github.com/pyrlyn/packages/tree/main/pyrlyn-kit | `:config` reads the config files as JSON trees with `toml` and edits them with `toml-aot`, which keeps comments for `cox config set`; `:tui` reads `keybindings.toml` with `toml`; `:plugin-api` reads `plugin.toml` with `toml`; `:render` reads and edits theme files the same way; native targets only |
| `pyrlyn.kit:yaml-aot` (same pin) | local | https://github.com/pyrlyn/packages/tree/main/pyrlyn-kit | `:ext` reads the YAML front matter of skills, slash commands and agent definitions as JSON trees; native targets only |
| `pyrlyn.kit:cli` (same pin) | local | https://github.com/pyrlyn/packages/tree/main/pyrlyn-kit | The `cox` command line with clap 4.6 parser, help and errors; native targets only |
| `pyrlyn.kwa:runtime` (`pyrlyn/kwa` 0e1977c, `main`) | local | https://github.com/pyrlyn/kwa | The WebAssembly engine of `:plugin-host`: decode, validate, the interpreter, host functions and WASI preview 1; macOS and Linux only |
| `io.github.pyrlyn:tessera-widgets` (`pyrlyn/tessera` 20122b2, branch `cox-k6`) | local | https://github.com/pyrlyn/tessera | The terminal UI of `:tui`: the inline screen, input with the kitty keyboard protocol, and the headless terminal its tests read; macOS and Linux only |

### C sources fetched at build time

No package manager ships a tree-sitter grammar for Kotlin/Native, so `scripts/grammars.py` downloads the generated
C and its `highlights.scm` at the commit pinned in `data/grammars.json`, checks every file against its recorded
SHA-256, and cinterop compiles the C into `:syntax` with the Kotlin/Native toolchain of each target; the queries are
compiled in as strings. Nothing is committed.

| Package | Where | Source | Why here |
| --- | --- | --- | --- |
| tree-sitter-bash v0.25.1 | local | https://github.com/tree-sitter/tree-sitter-bash | The parse tree the shell risk classifier walks; shell highlighting |
| tree-sitter-go v0.25.0 | local | https://github.com/tree-sitter/tree-sitter-go | Outlines of `read`; highlighting |
| tree-sitter-python v0.25.0 | local | https://github.com/tree-sitter/tree-sitter-python | Outlines of `read`; highlighting |
| tree-sitter-rust v0.24.2 | local | https://github.com/tree-sitter/tree-sitter-rust | Outlines of `read`; highlighting |
| tree-sitter-typescript v0.23.2 (typescript and tsx) | local | https://github.com/tree-sitter/tree-sitter-typescript | Outlines of `read`; highlighting, JavaScript included |
| tree-sitter-javascript v0.23.1 (queries only) | local | https://github.com/tree-sitter/tree-sitter-javascript | The highlight queries the TypeScript and TSX ones extend |
| tree-sitter-dockerfile v0.2.0 | local | https://github.com/camdencheek/tree-sitter-dockerfile | Highlighting of Dockerfiles and Containerfiles |

### GitHub Actions

| Package | Where | Source | Why here |
| --- | --- | --- | --- |
| `actions/checkout` v7.0.1 | CI | https://github.com/actions/checkout | Checks the repository out |
| `jdx/mise-action` v5.5.0 | CI | https://github.com/jdx/mise-action | Installs the tools pinned in `mise.toml` |
| `actions/cache` v6.1.0 | CI | https://github.com/actions/cache | Caches the Kotlin/Native compiler and Gradle downloads |
