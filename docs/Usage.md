---
title: Usage
tags:
  - cox
  - guide
---

# Usage

How to run cox and what its command line offers. The command tree is defined in
[Commands.kt](../modules/cli/src/nativeMain/kotlin/cox/cli/Commands.kt) and the files next to it;
`cox --help` and `cox <command> --help` print the same text.

## Getting a binary

There is no packaged release, so cox is built from source ([[Build]]):

```bash
mise install
mise exec -- ./gradlew check
modules/cli/build/bin/macosArm64/debugExecutable/cox.kexe --version
```

## Commands

| Command | What it does |
|---|---|
| `cox [PROMPT]` | Opens the interactive terminal UI on a session, with an optional first-turn prompt. `--resume <ID>` resumes a session, `--continue` continues the latest session for the current directory. macOS and Linux only |
| `cox --plain` | The plain surface for screen readers: labelled lines, numbered prompts, no cursor movement. Also selected by `COX_PLAIN=1` or the config key `tui.screen_reader` |
| `cox run -p <TEXT>` | A headless run of one prompt |
| `cox sessions [ID]` | Lists sessions, prints one session's record, or searches session text with `--grep <QUERY>`; `--limit <N>` (default 20), `--json` |
| `cox expand <ID>` | Prints the full text of a tool output that was shortened, by the archive id shown next to it; `--lines <START-END>` prints only those lines, numbered |
| `cox stats` | Usage and cost: `--session <ID>`, `--cache`, `--day`, `--month`, `--project [SLUG]`, `--json`, `--csv` |
| `cox config show\|get\|set\|path` | Reads or writes the configuration; `show --sources` also prints which layer set each key |
| `cox mcp [serve]` | Serves the built-in tools over MCP on stdio. `--allow-write` also serves `edit`, `write` and `apply_patch`; `--tools <A,B>` serves exactly the named tools |
| `cox mcp login\|logout <server>` | Logs in to an HTTP MCP server with OAuth in the browser, or forgets its token |
| `cox mcp trust [server]` | Approves a server's current tool definitions, or lists tools that are pending or changed |
| `cox mcp list` | The MCP servers in effect: name, transport and where each is configured |
| `cox plugin list\|install\|link\|enable\|disable\|update\|remove` | Manages WebAssembly plugins; see [[#Plugins]] |
| `cox doctor` | Reports why cox will or will not work on this machine |
| `cox completions <shell>` | Prints a shell completion script without starting a session |
| `cox acp` | The Agent Client Protocol server on stdio |
| `cox app-server --stdio` | Serves this machine's sessions to a remote desktop app on stdin and stdout |

### Headless runs

```bash
cox run -p "hi"
```

| Flag | Meaning |
|---|---|
| `-p`, `--prompt <TEXT>` | The prompt to run |
| `--prompt-stdin` | Read the prompt from the first stdin line, a JSON string; the rest of stdin stays the approvals channel |
| `--output-format <FORMAT>` | `text`, `json` or `stream-json` |
| `--max-turns <N>` | Cap provider calls for this run (overrides `core.max_turns`) |
| `--json-schema <FILE>` | Check the final answer against a JSON Schema; on a mismatch one more turn gets the errors, and a second mismatch fails the run |
| `--allowed-tools <A,B>` | Tool allow-list for this run |
| `--answer <TEXT>` | Pre-supplied answer to the next approval prompt |
| `--continue`, `--resume <ID>` | Continue the most recent session, or resume one by id |
| `--deep` | Route this run through the `think` tier |

The result goes to standard output and nothing else does:

| Format | Standard output |
|---|---|
| `text` | The final answer |
| `json` | One line: `session`, `result`, `usage`, `cost_usd`, `turns`, `stop`, `denied`, `exit_code` |
| `stream-json` | Every event as one JSON line, then the `json` line with `type` (`result`) and `is_error` added |

Warnings and errors go to standard error in every format: `cox: warning: …` for what the run got past, and one
`Error: …` line when the exit code is not 0. After a `--json-schema` mismatch a `- …` line follows for each thing
wrong with the last answer.

| Exit code | Meaning |
|---|---|
| 0 | The run ended cleanly, the `--max-turns` limit included |
| 1 | An error: the provider failed, the session could not open, a flag's value was refused or the answer does not match `--json-schema` |
| 2 | A tool call was denied, or the turn was refused. A line the parser cannot read exits with 2 too, and prints its usage on standard error |
| 3 | The budget cap stopped the run |
| 4 | The run was interrupted |

The shapes are held by the cases in [fixtures/cmd](../fixtures/cmd) and [fixtures/run](../fixtures/run), and the
behaviour is specified in [[k5-surfaces#:session and cox run -p (K5b)]].

### Global flags

These work on every command; each overrides a configuration key for one invocation
([Flags.kt](../modules/cli/src/nativeMain/kotlin/cox/cli/Flags.kt)).

| Flag | Overrides |
|---|---|
| `--provider <NAME>`, `--model <ID>` | `tiers.code.provider`, `tiers.code.model` |
| `--tier <TIER=MODEL>` (repeatable) | `tiers.<tier>.model` |
| `--sandbox <MODE>` | `sandbox.mode` |
| `--permission-mode <MODE>` | `permissions.mode` |
| `--mode architect\|editor` | `core.mode` |
| `--approve <POLICY>` | `permissions.approval` |
| `--budget <USD>` | `budget.session_usd` |
| `--profile <NAME>` | `core.profile` |
| `--cwd <DIR>`, `--add-dir <DIR>` (repeatable) | `core.workspace_roots` |
| `--home <DIR>` | `core.home` |
| `-v`, `-vv` | `core.log_level`: debug, trace |
| `--no-hooks`, `--no-mcp`, `--no-plugins` | `hooks.enabled`, `mcp.enabled`, `plugins.enabled` |

Three more global flags set no configuration key: `--json` asks for machine-readable output where a command
supports it, `--worktree <NAME>` works in a git worktree on branch `NAME`, and `--on <TARGET>` runs the session
on a target (`ssh:<host>`, `docker:<container>`, `lima:<instance>`, `colima:<profile>` or a configured name)
instead of the local machine. See [[k5-surfaces#MCP, run targets, doctor and completions (K5w)]].

### Plugins

| Command | What it does |
|---|---|
| `cox plugin list` | Discovered plugins: source, version, digest, grant state, declared capabilities |
| `cox plugin install <SOURCE>` | Installs a local package directory, an `https://` `.tar.gz` archive (with `--sha256`) or a `git+<url>` repository (with `--rev`, optionally `--path`), then asks for its capabilities |
| `cox plugin link <dir>` | Uses a built plugin in place, without installing it |
| `cox plugin enable <id>`, `cox plugin disable <id>` | Grants a plugin its capabilities on approval, or clears the grant; `--project` selects a project plugin |
| `cox plugin update <ids>` or `--all` | Re-reads each plugin's source and switches to it on approval; `--check` changes nothing, `--rollback` returns to the kept previous version |
| `cox plugin remove <id>` | Disables the plugin and deletes its directory, grants and stored data; `--keep-data` keeps the data |

Plugins load on macOS and Linux only. The plugin model is specified in [[k7-extensions]].

## Configuration

The configuration is layered, lowest first: built-in defaults, the user file, the project file, the Claude Code
settings import, `COX_*` environment variables, then command-line flags
([[k5-surfaces#:config]]).

| Layer | Where |
|---|---|
| Defaults | [data/config/default.toml](../data/config/default.toml), compiled in; every layer is checked against [data/config-schema/config.jsonschema](../data/config-schema/config.jsonschema) |
| User | `<cox home>/config.toml` |
| Project | `<git root>/.cox/config.toml` |

The cox home is `COX_HOME`, else `.cox` in the user's home directory. A project file cannot set or widen
budgets, permissions, the sandbox or anything that names a program, a host or a provider endpoint: such a key is
reverted and a warning is printed.

```bash
cox config path                         # the user config file
cox config show --sources               # every effective key and the layer that set it
cox config get tiers.code.model
cox config set tiers.code.model <ID>    # edits the user file and keeps its comments
```

Provider API keys are read from the environment variable each provider section names in `api_key_env`
(`ANTHROPIC_API_KEY` and `OPENAI_API_KEY` in the defaults), else from the keyring.

`context.repomap_budget_tokens` (0, which is off) puts a map of the repository into the system prompt: its files, the
recently changed ones first, and what each defines. In a session `/repomap` says whether there is one and
`/repomap refresh` draws it anew ([[k8-repo-map]]).

cox sends no telemetry by default. `telemetry.otel = true` with `telemetry.endpoint` exports the times, token
counts and costs of a session to your own OpenTelemetry collector, without any text of the session
([[k11-telemetry]]).
