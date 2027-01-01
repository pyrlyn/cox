# cox: instructions for agents

**What this is.** A modular terminal coding agent, rewritten from the archived Rust implementation in Kotlin
Multiplatform with Kotlin/Native as the runtime. One core, one `Submission` in and `Event` out stream, several
surfaces. The archive ([pyrlyn-archive/cox](https://github.com/pyrlyn-archive/cox) at `1e4aa23`) is the
behavioural reference and is read-only.

If an `AGENTS.md` or `CLAUDE.md` exists higher in the tree, follow it too. On conflict, ask the creator.

## Read first

- [README.md](README.md): the project, the stack, the rules.
- [docs/plan.md](docs/plan.md): decisions D1-D16, the crate-to-module map, risks, milestones K0-K11 with exit
  checks. Do not re-argue a decision in a task.
- [docs/tasks.md](docs/tasks.md) and the GitHub issues: every task. `status:done` was done in the archive (a
  reference), `status:todo` is carried over, `status:new` is new work.
- [docs/design/](docs/design/): one design doc per milestone, [modules.md](docs/design/modules.md) for module
  boundaries, [dependencies.md](docs/design/dependencies.md) for what may be added.

## Commands

Tools come from `mise.toml`; run `mise install` once. Nothing is installed or switched globally.

```bash
mise run check                    # everything CI runs: ci:check, fixtures:check, models:check, scripts:test, ./gradlew check
mise exec -- ./gradlew check      # compile and link every target, host tests, ktlint, detekt, module graph
mise exec -- ./gradlew :core:jvmTest          # one module's common tests, no native link: the fast loop
mise exec -- ./gradlew :core:macosArm64Test   # one module's tests as native code on the host
mise run ci:gen                   # after editing ci/cue: regenerate .github/workflows/
mise run fixtures:gen             # after editing fixtures/scenarios/*.toml: rewrite the JSON twins
mise run fixtures:plugins -- <archive checkout>   # rebuild fixtures/plugins from the archive's plugin sources
mise run bench:context            # what each context mechanism saves over written sessions (JVM, offline)
mise run bench:plugins            # the plugin start and call times on kwa (release build, host target)
mise run models:gen -- --models-dev <api.json>   # refresh data/models/ from a models.dev dump
mise exec -- ktlint --format "modules/*/src/**/*.kt" "modules/*/*.kts"   # fix formatting
```

`./gradlew ktlint detekt` reports what `check` would; detekt runs with its default rules (function length,
complexity, return and parameter counts), so keep functions small.

## Layout

| Path | Owns |
|---|---|
| `modules/<name>/` | The module `:<name>`. Rows, reasons and allowed dependencies: [modules.md](docs/design/modules.md) |
| `build-logic/` | Convention plugins (`cox.module`, `cox.root`) and the tasks behind `check` |
| `ci/` | The CI workflows in CUE. `.github/workflows/` is generated; never edit it |
| `config/detekt.yml` | detekt rules that differ from the defaults |
| `fixtures/` | Test data taken from the archive by `scripts/archive_fixtures.py`, and the archive's plugins built by `scripts/plugin_fixtures.py` into `fixtures/plugins`; never edited by hand. The exception is `fixtures/run`, cox's own `cox run` cases: edit the `.toml` and run `mise run fixtures:gen`. A module embeds a directory of it into its tests with `embedFixtures` |
| `data/models/` | The model and price rows `:models` embeds; written only by `scripts/models_data.py`, never by hand |
| `scripts/` | Python scripts (standard library only) with their tests |
| `docs/` | Plan, tasks, archive analysis and design docs |
| `mise.toml` | Every tool version, and the `mise run` tasks |

## Rules

- **Milestones in order.** K0 to K11; do not start one before the previous exit check passes and its command
  and output are in a pull request. K9 (Weft) is deferred: do not start it.
- **Targets.** `macosArm64`, `linuxX64`, `mingwX64`; `jvm` for tests only. No other target without a request.
- **Port behaviour, not syntax.** Idiomatic Kotlin, coroutines, `expect`/`actual` for platform code. Every
  ported crate brings its tests; the archive's scenarios, cassettes and security regressions must pass.
- **Module boundaries.** `:core` does no I/O; it talks to the world through interfaces in `:protocol`. A new
  dependency between modules is a change to the table in `modules.md`, in the same pull request.
- **Dependencies.** No new library without Ivan's explicit approval, except tessera and kwa. Proposals go in
  [dependencies.md](docs/design/dependencies.md). The terminal UI is built only on tessera, WebAssembly plugins
  only on kwa; what they lack becomes an issue or pull request there, not a second stack here.
- **No magic numbers.** Named `const` or `enum` values only; the exceptions are `0`, `1`, `-1` and one-off
  assertions in tests. detekt enforces it.
- **No warnings.** Compiler warnings are errors; ktlint and detekt have no baseline.
- **Tests.** Every change has tests. A bug gets a failing test first, then the fix. No test touches the network
  or needs an API key.
- **Comments** say why, never what.
- **English everywhere** in the repository: code, comments, docs, commits, pull requests.
- **Tools through mise.** A tool version lives only in `mise.toml`; a library version only in
  `gradle/libs.versions.toml`. Scripts are Python.
- **No directory named `build` under `src`.** `.gitignore` hides it, so it would be missing from every other
  checkout; `checkSourcesTracked` fails on it.
- **A tool never opens a path itself.** It is constructed with the `ConfinedFiles` of `:sandbox` and reads and
  writes through it, with the roots of the call's `Workspace`; its tests run against `FakeConfinedFiles` of
  `:sandbox-testkit`. A path from a model, a plugin or a file is checked by `confine`, and no second guard is
  written beside it.
- **Secrets.** Never create, change or print one.
- **Ten attempts.** If the same error survives ten attempts, stop and describe what was tried.

## Documentation

Docs and specs are kept in Obsidian format. The repository root is the vault (`.obsidian/`);
notes live in `docs/` and start from `docs/Home.md`.

- Every note starts with YAML frontmatter: `title` and `tags` (the repository name plus the note
  type: `moc`, `overview`, `architecture`, `module`, `guide`, `reference`, `spec`, `research` or
  `adr`).
- Link notes with wiki-links (`[[Note]]`, `[[Note#Heading]]`, `[[Note|text]]`) and embed with
  `![[file]]`. Use Markdown links only for URLs and for source files and folders.
- Every new note is linked from `docs/Home.md` or from a note it links to. No orphan notes and no
  broken wiki-links.
- `README.md`, `AGENTS.md`, `CONTRIBUTING.md`, the changelog and the plan files stay plain GitHub
  Markdown.
- A change that alters behavior a note describes updates that note in the same pull request.

## Git and pull requests

- Never push to `main`. One task, one branch, one pull request (not a draft), small commits with one concern
  each.
- No force-push, no rebase and no amend of pushed commits; update a branch by merging `main` into it.
- Do not merge. Ivan merges, by squash, on his explicit word.
- The pull request says what was done, how to check it (commands and their output), its limits, and links the
  issues.
- After each milestone, report: what was done, the pull requests, the exit check result, open questions and
  what needs approval.

## CI workflows

`.github/workflows/*.yml` are generated from the CUE package in `ci/cue`, which takes the shared
rules from [pyrlyn/ci](https://github.com/pyrlyn/ci). Edit the CUE, never the YAML:

```bash
bash ci/cue/gen.sh         # write the workflows
bash ci/cue/gen.sh check   # fail when they differ
bash ci/cue/gen.sh update  # take the newest pyrlyn/ci, then write them
```
