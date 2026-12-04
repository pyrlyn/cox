package cox.cli

import cli.CommandBuilder
import cli.Matches
import cli.ValueKind
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

internal const val RUN = "run"

// clap reads `--max-turns` as a u32.
private val U32 = ValueKind.Ranged(0, UInt.MAX_VALUE.toLong())

/**
 * `cox run`: the archive's `RunArgs` with the flags a headless turn has in this build. `--loop`, `--max-iterations`,
 * `--image` and `--autonomous` join with what they drive (docs/design/k5-surfaces.md).
 */
internal fun CommandBuilder.runCommand() {
    subcommand(RUN) {
        doc("Headless run: `cox run -p <prompt>`.")
        option("prompt") {
            short = 'p'
            valueName = "TEXT"
            doc("The prompt to run headlessly.")
        }
        flag("prompt_stdin") {
            conflictsWith("prompt")
            doc(
                "Read the prompt from the first stdin line, a JSON string; the rest of\n" +
                    "stdin stays the approvals channel. What `--on` sends, so the prompt\n" +
                    "never reaches a remote command line (T68.6).",
            )
        }
        option("output_format") {
            valueName = "FORMAT"
            doc("Output shape: `text` | `json` | `stream-json`.")
        }
        option("max_turns") {
            valueName = "N"
            value = U32
            doc("Cap provider calls for this run (overrides `core.max_turns`).")
        }
        option("json_schema") {
            valueName = "FILE"
            value = ValueKind.NonEmpty
            doc(
                "Check the final answer against this JSON Schema; on a mismatch one more\n" +
                    "turn gets the errors, and a second mismatch fails the run (T67.11).",
            )
        }
        runAnswers()
    }
}

private fun CommandBuilder.runAnswers() {
    option("allowed_tools") {
        valueName = "A,B"
        doc("Comma-separated tool allow-list for this run.")
    }
    option("answer") {
        valueName = "TEXT"
        doc("Pre-supplied answer to the next approval prompt, if one is asked.")
    }
    flag("continue") {
        conflictsWith("resume")
        doc("Continue the most recent session.")
    }
    option("resume") {
        valueName = "ID"
        doc("Resume a specific session by id.")
    }
    flag("deep") { doc("Route this run through the `think` tier (implies confirmation).") }
}

/** The config keys `cox run`'s own flags set: `--max-turns` is `core.max_turns` for this run. */
internal fun runFlagLayer(matches: Matches): Map<String, JsonElement> =
    matches.value("max_turns")?.let { mapOf(FLAG_KEYS.getValue("max-turns") to JsonPrimitive(maxTurns(it))) }
        ?: emptyMap()

// The parser checked the u32 range; the core counts in an Int, and no run gets near either.
private fun maxTurns(text: String): Int = text.toLong().coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
