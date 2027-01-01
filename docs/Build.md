---
title: Build and test
tags:
  - cox
  - guide
---

# Build and test

How to build, test and lint cox, and what CI runs. The design behind the build, the toolchain pins and the
quality gates is in [[k0-foundation]]; [toolchain.md](../toolchain.md) lists every program and package with
the reason it is here.

## Toolchain

Every tool version lives in [mise.toml](../mise.toml); run `mise install` once in the repository. Nothing is
installed or switched globally. Library versions live in
[gradle/libs.versions.toml](../gradle/libs.versions.toml).

| Tool | Pin | Used for |
|---|---|---|
| Java (Temurin) | 25 | Runs Gradle and the Kotlin compiler; never shipped |
| Kotlin | 2.5.0 | The Kotlin version of the whole build, Gradle plugin and Kotlin/Native compiler |
| Gradle | 9.9.3 | Regenerates the wrapper; builds go through `./gradlew` |
| ktlint | 1.8.0 | Formatting check |
| detekt | 1.23.8 | Static analysis |
| CUE | 0.18.0 | Generates the CI workflows from `ci/cue` |
| actionlint | 1.7.12 | Lints the generated workflows |
| Python | 3.15.2 | The scripts in `scripts/` (standard library only) |
| uv | 0.13.9 | Runs the Python scripts and their tests |
| Rust, Go, TinyGo, wasm-tools | see `mise.toml` | Only `mise run fixtures:plugins`, which rebuilds `fixtures/plugins` |

`git` and `python3` must be on the path: Gradle's settings script runs
[scripts/shared_builds.py](../scripts/shared_builds.py) to check out the pinned pyrlyn builds
([data/shared-builds.json](../data/shared-builds.json)) under `build/shared` before it includes them.

## Commands

```bash
mise run check                                # everything CI runs
mise exec -- ./gradlew check                  # compile and link every target, host tests, ktlint, detekt, module graph
mise exec -- ./gradlew :core:jvmTest          # one module's common tests, no native link: the fast loop
mise exec -- ./gradlew :core:macosArm64Test   # one module's tests as native code on the host
mise exec -- ktlint --format "modules/*/src/**/*.kt" "modules/*/*.kts"   # fix formatting
```

`mise run check` runs `ci:check`, `fixtures:check`, `models:check` and `scripts:test`, then
`./gradlew check --console=plain`.

The linked debug binary of the host is under `modules/cli/build/bin/`, for example:

```bash
modules/cli/build/bin/macosArm64/debugExecutable/cox.kexe --version
```

## What `./gradlew check` checks

| Gate | Task | Fails on |
|---|---|---|
| Compiler | compile and link tasks of every target | Any error or warning; warnings are errors |
| Tests | `allTests` | A failing test on the host target or on the JVM |
| Formatting | `ktlint` | Any finding; the style is in [.editorconfig](../.editorconfig) |
| Static analysis | `detekt` | Any finding; [config/detekt.yml](../config/detekt.yml) holds the rules that differ from the defaults |
| Module graph | `checkModuleGraph`, `moduleGraphSelfTest` | A dependency the table in [[modules]] does not allow, a module without a row, a cycle |
| Toolchain | `checkToolchainPins` | A Gradle wrapper that differs from the `gradle` pin in `mise.toml` |
| Sources in git | `checkSourcesTracked` | A file under a `src` directory that `.gitignore` hides |
| Binary | `:cli:smokeTest` | The linked `cox --version` not agreeing with the build's version |

There is no baseline for ktlint or detekt. Tests touch no network and need no API key.

> [!warning]
> `checkModuleGraph` parses the table in [[modules]]. A row there is a build rule: keep the first cell a module
> path in backticks and the second cell its allowed dependencies.

## Other mise tasks

| Task | What it does |
|---|---|
| `mise run ci:gen` | Regenerates `.github/workflows/*.yml` from `ci/cue` |
| `mise run ci:check` | Fails when a workflow differs from `ci/cue`, then runs actionlint |
| `mise run scripts:test` | Unit tests of the Python scripts |
| `mise run fixtures:gen` | Rewrites every `.json` twin (`fixtures/scenarios`, `fixtures/run`, `data/config`, `data/themes`) from its `.toml` |
| `mise run fixtures:import -- <dir>` | Copies the listed fixtures from an archive checkout, then regenerates |
| `mise run fixtures:check` | Fails when a JSON twin differs from its TOML, or a plugin binary from its checksum |
| `mise run fixtures:plugins -- <archive checkout>` | Rebuilds `fixtures/plugins` from the archive's plugin sources |
| `mise run bench:plugins` | Times the plugin fixtures on kwa (`./gradlew :plugin-host:benchPlugins`) |
| `mise run models:gen -- --archive <dir>` or `-- --models-dev <api.json>` | Rewrites `data/models/*.json` |
| `mise run models:check` | Fails when `data/models/*.json` is malformed, inconsistent or not canonical |
| `mise run grammars:lock` | Resolves each tag in `data/grammars.json` to its commit and rewrites the file hashes (needs the network) |

## Generated and vendored files

- `.github/workflows/` is generated from [ci/cue](../ci/cue), with the shared rules of
  [pyrlyn/ci](https://github.com/pyrlyn/ci); never edit it by hand. `bash ci/cue/gen.sh update` takes the newest rules.
- `fixtures/` is test data taken from the archive by the scripts; never edited by hand. Only `fixtures/run`, cox's own
  cases of `cox run`, is: edit its `.toml` files and run `mise run fixtures:gen`.
- `data/models/` is written only by [scripts/models_data.py](../scripts/models_data.py).

## CI

The workflow `ci` runs on `ubuntu-24.04`: on pushes to `main`, and once per pull request, when it is opened,
reopened or marked ready for review. Drafts and later pushes start nothing; comment `/ci` or `run ci` on the pull
request to run it for the last commit (workflow `ci-command`). A failed job stops the rest. The jobs, in order:

- **lint**: installs the pinned tools with mise, then runs `mise run ci:check`, `mise run fixtures:check`,
  `mise run models:check` and the checkers of `./gradlew check` that compile nothing of cox: ktlint, detekt, the
  module graph, the toolchain pins and the tracked sources. The two jobs below wait for it.
- **check**: installs bubblewrap, then runs `mise run scripts:test` and `./gradlew check --console=plain`. It compiles and tests `linuxX64` with the sandbox tests under bubblewrap,
  and compiles `mingwX64`.
- **sandbox-landlock**: removes bubblewrap and runs
  `./gradlew :sandbox:linuxX64Test :tools:linuxX64Test --console=plain`, so the Landlock fallback is tested
  too.

macOS is not built in CI; it is checked on a developer Mac with `mise run check`.
