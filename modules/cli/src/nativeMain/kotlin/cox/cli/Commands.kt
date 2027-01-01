package cox.cli

import cli.Command
import cli.CommandBuilder
import cli.PossibleValue
import cli.ValueKind
import cli.command

internal const val BIN = "cox"
internal const val SESSIONS = "sessions"
internal const val STATS = "stats"

/**
 * The `cox` command tree, the archive's clap `Cli` with the commands that run so far; each later one joins with
 * its implementation. Help, errors and the version line are clap's, byte for byte, through the kit's parser.
 */
internal fun coxCommand(): Command =
    command(BIN) {
        version = COX_VERSION
        about = "cox — a modular terminal coding agent"
        positional("prompt") { doc("First-turn prompt for the interactive TUI.") }
        option("resume") {
            valueName = "ID"
            conflictsWith("continue")
            doc("Resume a specific session in the interactive TUI.")
        }
        flag("continue") {
            conflictsWith("resume")
            doc("Continue the latest session for this cwd in the interactive TUI.")
        }
        globalFlags()
        flag("plain") {
            doc(
                "Plain surface for screen readers: labelled lines, numbered prompts,\n" +
                    "no cursor movement (also `COX_PLAIN=1`, `tui.screen_reader`).",
            )
        }
        runCommand()
        sessionsCommand()
        expandCommand()
        statsCommand()
        configCommand()
        mcpCommand()
        pluginCommand()
        doctorCommand()
        completionsCommand()
        subcommand(ACP) { doc("Agent Client Protocol server on stdio.") }
        appServerCommand()
    }

private fun CommandBuilder.globalFlags() {
    globalOverrides()
    globalPlaces()
}

private fun CommandBuilder.globalOverrides() {
    globalOption("provider", "NAME", "Override the `code` tier's provider.")
    globalOption("model", "ID", "Override the `code` tier's model.")
    option("tier") {
        global = true
        multiple = true
        valueName = "TIER=MODEL"
        doc("Override one tier's model, `TIER=MODEL` (repeatable).")
    }
    globalOption("sandbox", "MODE", "Override `sandbox.mode`. `danger-full-access` is flag-only.")
    globalOption(
        "permission_mode",
        "MODE",
        "Override `permissions.mode`. `bypass` is flag-only and shows a persistent banner.",
    )
    option("mode") {
        global = true
        valueName = "MODE"
        value = ValueKind.OneOf(listOf(PossibleValue("architect"), PossibleValue("editor")))
        doc(
            "Override `core.mode`: `architect` (plan + think tier) or `editor`.\n" +
                "In `cox run`, `--mode architect` is also the think-tier consent.",
        )
    }
    globalOption("approve", "POLICY", "Override `permissions.approval`.")
    globalOption("budget", "USD", "Override `budget.session_usd`.")
    globalOption(
        "profile",
        "NAME",
        "Assembled-prefix profile: `minimal` keeps the core tools, the short\n" +
            "system prompt and no skills/memory index (T30.1).",
    )
}

private fun CommandBuilder.globalPlaces() {
    globalOption(
        "on",
        "TARGET",
        "Run the session on a target (`ssh:<host>`, `docker:<container>`,\n" +
            "`lima:<instance>`, `colima:<profile>` or a configured name) instead of\n" +
            "here (T68.6). Only `--model`, `--mode`, `--permission-mode`,\n" +
            "`--sandbox`, `--max-turns`, `--output-format`, `--resume` and\n" +
            "`--continue` are forwarded; the directory is the target's `cwd`.",
    )
    globalOption("cwd", "DIR", "Run as if started from this directory.", ValueKind.NonEmpty)
    option("add_dir") {
        global = true
        multiple = true
        valueName = "DIR"
        value = ValueKind.NonEmpty
        doc("Add an extra workspace root (repeatable).")
    }
    globalOption(
        "worktree",
        "NAME",
        "Work in the git worktree `_worktrees/<repo>-<NAME>` on branch `NAME`,\n" +
            "created if missing; the main checkout stays readable as a second root.",
    )
    globalOption("home", "DIR", "Override `core.home` (same effect as the `COX_HOME` env var).", ValueKind.NonEmpty)
    globalSwitches()
}

private fun CommandBuilder.globalSwitches() {
    flag("verbose") {
        short = 'v'
        global = true
        // clap counts `-v`s; the kit only lets one repeat, so the count is taken from the line (see [verbosity]).
        multiple = true
        doc("Increase log verbosity: `-v` debug, `-vv` trace.")
    }
    globalFlag("json", "Machine-readable output where supported.")
    globalFlag("no_hooks", "Disable hooks for this invocation.")
    globalFlag("no_mcp", "Disable MCP servers for this invocation.")
    globalFlag("no_plugins", "Load no WASM plugins for this invocation (T33.6).")
}

private fun CommandBuilder.globalOption(
    id: String,
    valueName: String,
    help: String,
    kind: ValueKind = ValueKind.Text,
) {
    option(id) {
        global = true
        this.valueName = valueName
        value = kind
        doc(help)
    }
}

private fun CommandBuilder.globalFlag(
    id: String,
    help: String,
) {
    flag(id) {
        global = true
        doc(help)
    }
}

private fun CommandBuilder.sessionsCommand() {
    subcommand(SESSIONS) {
        doc("List / search rollouts.")
        positional("id") {
            valueName = "ID"
            conflictsWith("grep")
            doc("Print one session's record (times, provider, model, effort, tokens).")
        }
        option("grep") {
            valueName = "QUERY"
            doc("Full-text search over indexed session text.")
        }
        flag("json") { doc("Machine-readable JSON output.") }
        option("limit") {
            valueName = "N"
            value = ValueKind.Size
            doc("Max sessions listed (default 20).")
        }
    }
}

private fun CommandBuilder.statsCommand() {
    subcommand(STATS) {
        doc("Usage and cost stats.")
        option("session") {
            valueName = "ID"
            doc("Print stats for a specific session by id.")
        }
        flag("cache") { doc("Only cache diagnostics: per-turn read ratio plus cache-miss turns.") }
        flag("day") { doc("Group usage by day, broken down by tier and job.") }
        flag("month") { doc("Group usage by month, broken down by tier and job.") }
        option("project") {
            valueName = "SLUG"
            doc("Print totals for one project slug (or every project when omitted).")
        }
        flag("json") { doc("Machine-readable JSON output.") }
        flag("csv") { doc("Machine-readable CSV output.") }
    }
}

private fun CommandBuilder.configCommand() {
    subcommand("config") {
        doc("Read or write config.")
        subcommandRequired = true
        subcommand("show") {
            doc("Print every effective config key.")
            flag("sources") { doc("Also print which layer set each key (`default|user|project|env|flag`).") }
        }
        subcommand("get") {
            doc("Print one config key's effective value.")
            positional("key") {
                required = true
                doc("Dotted config key, e.g. `tiers.code.model`.")
            }
        }
        subcommand("set") {
            doc("Set one config key in the user config file (preserves comments).")
            positional("key") {
                required = true
                doc("Dotted config key, e.g. `tiers.code.model`.")
            }
            positional("value") {
                required = true
                doc("The new value, parsed as TOML (so `5`, `true`, `\"text\"`, `[1,2]` all work).")
            }
        }
        subcommand("path") { doc("Print the user config file path.") }
    }
}
