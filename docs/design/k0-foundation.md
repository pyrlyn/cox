---
title: "K0 Foundation"
tags:
  - cox
  - spec
---

# K0 Foundation

The design of the build, the toolchain, CI and the quality gates. Module boundaries are in
[[modules|modules.md]]; libraries waiting for approval are in [[dependencies|dependencies.md]].

## Build

- One Gradle build. `settings.gradle.kts` includes every directory under `modules/` that has a
  `build.gradle.kts` as the module `:<name>`.
- `build-logic/` is an included build with two convention plugins: `cox.module` (targets, explicit API, warnings
  as errors, `kotlin.test`, a `jvm` test target, compile and link every target in `check`) and `cox.root` (the repository-wide checks).
- Targets: `macosArm64`, `linuxX64`, `mingwX64`. A Mac compiles and links all three and runs the macOS tests;
  Linux compiles and links Linux and Windows and runs the Linux tests. Windows tests need a Windows host (K11).
- A `jvm` target exists only to run the common tests without a native link (JUnit 6 through
  `kotlin-test-junit5`). It is never shipped.
- Library versions live in `gradle/libs.versions.toml`; tool versions do not (see below).
- The version of cox is `version` in `gradle.properties`. `:cli` generates `BuildInfo.kt` from it, and
  `:cli:smokeTest` runs the linked binary of the host with `--version` to prove it starts and agrees.

## Toolchain

`mise.toml` is the only place a tool version lives:

- The Kotlin Gradle plugin takes its version from the `kotlin` pin (`gradle/mise-pins.gradle.kts`, applied by
  both `build-logic` and the root project).
- The Gradle wrapper must carry a version, so `checkToolchainPins` fails when it differs from the `gradle` pin.
- ktlint and detekt are the command-line tools pinned there, run by Gradle tasks. They are not Gradle plugins,
  which would put their versions in the build files.

To change a version: edit `mise.toml`, run `mise install`; for Gradle also
`mise exec -- gradle wrapper --gradle-version <version>`.

## Quality gates

`./gradlew check` runs all of them; there is no baseline and no warning is tolerated.

| Gate | Task | What fails it |
|---|---|---|
| Compiler | `compileKotlin*`, `compileTestKotlin*`, `linkDebugExecutable*` | Any error or warning, on any target |
| Tests | `allTests` | A failing test on the host target or on the JVM |
| Formatting | `ktlint` | Any ktlint finding (`.editorconfig` holds the style) |
| Static analysis | `detekt` | Any detekt finding. `MagicNumber` allows only `0`, `1` and `-1` outside tests (`config/detekt.yml`) |
| Module graph | `checkModuleGraph`, `moduleGraphSelfTest` | An edge the table in `modules.md` does not allow, a module without a row, a cycle |
| Toolchain | `checkToolchainPins` | A Gradle wrapper that differs from `mise.toml` |
| Sources in git | `checkSourcesTracked` | A file under a `src` directory that `.gitignore` hides, such as a package directory named `build` |
| Binary | `:cli:smokeTest` | `cox --version` not printing `cox <version>` |

## CI

The workflows are CUE (`ci/cue`, on top of [pyrlyn/ci](https://github.com/pyrlyn/ci)). `mise run ci:gen` writes `.github/workflows/<name>.yml` from
`workflows.<name>`; `mise run ci:check` fails when a file differs from what CUE produces,
then lints the result with actionlint. CI runs `ci:check` first, so a hand edit of the YAML cannot merge.

On Linux x64, a lint job (`ci:check`, the data checks, ktlint, detekt) runs first, then the script tests and
`./gradlew check`; [[Build#CI]] lists the jobs and says what starts them.
Third-party actions are pinned by commit. macOS is checked on a developer Mac with `mise run check`, which runs
the same steps; a macOS and a Windows job are decisions for K11.

## Scripts

Scripts are Python with the standard library only, run through `uv`. Each has unit tests next to it
(`scripts/test_*.py`, `mise run scripts:test`) that need no network and no tools.

## Known limits

- Linking a debug binary on macOS prints `warning: could not open ...-cache.a(...)` lines from `dsymutil` about
  the Kotlin/Native 2.5.0 compiler caches (seen with Xcode 27.2). The binaries and tests are not affected.
- detekt 1.23.8 is the latest stable release and is built on an older Kotlin compiler. It reads cox's sources
  without type resolution; a Kotlin syntax it cannot parse would need detekt 2.0, still in alpha.
- `uv` is pinned to 0.13.9, not the latest 0.13.12, whose release attestation could not be verified from the
  development machine on 2026-12-03.
