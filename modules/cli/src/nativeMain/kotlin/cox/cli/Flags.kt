package cox.cli

import cli.Matches
import cox.config.treeOf
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * The dotted config key each long flag overrides (plan §1.12: every flag maps to a config key). A `runtime.` key is
 * no config field: the flag is a parameter of this one invocation, read off the command line by its command.
 */
internal val FLAG_KEYS: Map<String, String> =
    mapOf(
        "provider" to "tiers.code.provider",
        "model" to "tiers.code.model",
        "tier" to "tiers.<tier>.model",
        "sandbox" to "sandbox.mode",
        "permission-mode" to "permissions.mode",
        "mode" to "core.mode",
        "approve" to "permissions.approval",
        "budget" to "budget.session_usd",
        "profile" to "core.profile",
        "cwd" to "core.workspace_roots",
        "add-dir" to "core.workspace_roots",
        "worktree" to "runtime.worktree",
        "home" to "core.home",
        "verbose" to "core.log_level",
        "no-hooks" to "hooks.enabled",
        "no-mcp" to "mcp.enabled",
        "no-plugins" to "plugins.enabled",
        "plain" to "tui.screen_reader",
        "force" to "runtime.force",
        "prompt" to "runtime.prompt",
        "output-format" to "runtime.output_format",
        "max-turns" to "core.max_turns",
        "allowed-tools" to "permissions.allow",
        "answer" to "runtime.answer",
        "continue" to "runtime.continue",
        "resume" to "runtime.resume",
        "deep" to "runtime.deep",
        "image" to "runtime.image",
        "loop" to "runtime.loop",
        "max-iterations" to "runtime.max_iterations",
        "autonomous" to "runtime.autonomous",
        "project" to "runtime.project",
    )

/** A flag value cox refuses as clap would have: [text] is the whole message, printed with the usage exit code. */
internal class FlagException(
    val text: String,
) : Exception(text)

private val SCALARS = listOf("provider", "model", "sandbox", "permission-mode", "mode", "approve", "profile", "home")
private val SWITCHES = mapOf("no-hooks" to false, "no-mcp" to false, "no-plugins" to false)
private const val TRACE_AT = 2
private val SHORT_VERBOSE = Regex("-v+")

/**
 * The flag layer: only what was given, each at the key [FLAG_KEYS] names for it. [matches] is the deepest level of
 * the line, where every global is visible; [verbose] is how many `-v`s it had.
 */
internal fun flagLayer(
    matches: Matches,
    root: Matches,
    verbose: Int,
): JsonObject {
    val layer = mutableMapOf<String, JsonElement>()
    SCALARS.forEach { flag -> matches.value(flag.replace('-', '_'))?.let { layer[FLAG_KEYS.getValue(flag)] = it.json } }
    matches.values("tier").forEach { pair ->
        // A pair without `=` names no tier, and the archive skipped it the same way.
        if ('=' in pair) layer["tiers.${pair.substringBefore('=')}.model"] = pair.substringAfter('=').json
    }
    matches.value("budget")?.let { layer[FLAG_KEYS.getValue("budget")] = JsonPrimitive(usd(it)) }
    val roots = matches.values("add_dir") + listOfNotNull(matches.value("cwd"))
    if (roots.isNotEmpty()) layer[FLAG_KEYS.getValue("add-dir")] = JsonArray(roots.map { it.json })
    if (verbose > 0) layer[FLAG_KEYS.getValue("verbose")] = (if (verbose >= TRACE_AT) "trace" else "debug").json
    SWITCHES.forEach { (flag, value) ->
        if (matches.flag(flag.replace('-', '_'))) layer[FLAG_KEYS.getValue(flag)] = JsonPrimitive(value)
    }
    if (root.flag("plain")) layer[FLAG_KEYS.getValue("plain")] = JsonPrimitive(true)
    root.subcommand?.takeIf { it.name == RUN }?.let { layer += runFlagLayer(it.matches) }
    return treeOf(layer)
}

/** How many times the line said `-v` or `--verbose`, before a `--` ends the flags. */
internal fun verbosity(arguments: List<String>): Int =
    arguments.takeWhile { it != "--" }.sumOf { word ->
        when {
            word == "--verbose" -> 1
            SHORT_VERBOSE.matches(word) -> word.length - 1
            else -> 0
        }
    }

private val String.json: JsonPrimitive get() = JsonPrimitive(this)

private fun usd(text: String): Double =
    text.toDoubleOrNull()?.takeIf { it.isFinite() }
        ?: throw FlagException(
            "error: invalid value '$text' for '--budget <USD>': invalid float literal\n\n" +
                "For more information, try '--help'.\n",
        )
