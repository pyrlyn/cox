package cox.ext

import cox.protocol.CoxJson
import cox.protocol.Hook
import cox.protocol.HookConfig
import cox.protocol.HookEvent
import cox.protocol.HookKind
import cox.protocol.HookOutcome
import cox.protocol.HooksConfig
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** What one hook command gave back: its exit code (`null` when it was stopped), stdout and stderr. */
public class HookRun(
    public val code: Int?,
    public val stdout: String,
    public val stderr: String,
)

/**
 * Runs one hook's shell line with the payload on stdin. The session supplies one that goes through its sandbox and
 * process runner, as `bash` does; it throws [ExtException] when the command cannot start or runs past [timeout].
 */
public fun interface HookProcess {
    public suspend fun run(
        command: String,
        stdin: String,
        timeout: Duration,
    ): HookRun
}

/**
 * The `[[hooks.<Event>]]` commands over Claude Code's protocol: the payload on stdin, the verdict on stdout, exit 2
 * blocks. A hook that cannot run, times out or has a broken matcher comes back as [HookOutcome.Failed], which the
 * caller fails open on.
 */
public class ShellHooks(
    private val config: HooksConfig,
    private val process: HookProcess,
) : Hook {
    override fun interested(event: HookEvent): Boolean =
        config.enabled && !config.events[event.hookName].isNullOrEmpty()

    override suspend fun run(
        event: HookEvent,
        payload: JsonElement,
    ): HookOutcome {
        val hooks = config.events[event.hookName]?.takeIf { config.enabled } ?: return HookOutcome.Continue
        val tool = ((payload as? JsonObject)?.get("tool_name") as? JsonPrimitive)?.content.orEmpty()
        return Hooks.chain(hooks, payload) { hook, input -> one(hook, tool, input) }
    }

    private suspend fun one(
        hook: HookConfig,
        tool: String,
        payload: JsonElement,
    ): HookOutcome =
        try {
            when {
                // A prompt is judged by the core, which holds the provider; its text is never a shell line.
                hook.kind == HookKind.PROMPT -> HookOutcome.Continue

                !Hooks.matches(hook.matcher, tool) -> HookOutcome.Continue

                hook.kind == HookKind.HTTP -> HookOutcome.Failed("http hook ${hook.command}: not supported yet")

                else -> Hooks.outcome(process.run(hook.command, payload.toString(), limit(hook)))
            }
        } catch (e: ExtException) {
            HookOutcome.Failed("${hook.command}: ${e.message}")
        }

    private fun limit(hook: HookConfig): Duration = (hook.timeoutS ?: config.timeoutS).seconds
}

/**
 * Every hook source of a session as one [Hook]: the user's shell hooks first, so their own rules win, then plugin
 * hooks in plugin-id order whatever order they were loaded in.
 */
public class HookChain(
    shell: Hook?,
    plugins: List<Pair<String, Hook>>,
) : Hook {
    private val hooks = listOfNotNull(shell) + plugins.sortedBy { it.first }.map { it.second }

    override fun interested(event: HookEvent): Boolean = hooks.any { it.interested(event) }

    override suspend fun run(
        event: HookEvent,
        payload: JsonElement,
    ): HookOutcome =
        Hooks.chain(hooks.filter { it.interested(event) }, payload) { hook, input -> hook.run(event, input) }
}

/** The rules every hook source shares. */
public object Hooks {
    private const val BLOCK_EXIT = 2
    private const val BLOCKED = "blocked by hook"
    private const val CONTEXT = "additional_context"
    private const val REGEX_CHARS = ".$^*+?()[]{}|\\"

    /**
     * Steps run in order; the first [HookOutcome.Block] or [HookOutcome.Failed] ends the chain, and a
     * [HookOutcome.Modify] hands its input to the steps after it as `tool_input` and is the verdict unless a later
     * step modifies again. One rule for a source's own hooks and for the chain across sources, so they cannot drift.
     */
    public suspend fun <T> chain(
        steps: List<T>,
        payload: JsonElement,
        step: suspend (T, JsonElement) -> HookOutcome,
    ): HookOutcome {
        var input = payload
        var outcome: HookOutcome = HookOutcome.Continue
        for (item in steps) {
            val verdict = step(item, input)
            if (verdict is HookOutcome.Block || verdict is HookOutcome.Failed) return verdict
            if (verdict is HookOutcome.Modify) {
                input = (input as? JsonObject)?.let { JsonObject(it + ("tool_input" to verdict.input)) } ?: input
                outcome = verdict
            }
        }
        return outcome
    }

    /**
     * Claude Code's matcher: absent, empty or `*` is every tool; a word without regex characters is one tool's exact
     * name; anything else is a regex searched anywhere in the name. A broken regex throws [ExtException].
     */
    public fun matches(
        matcher: String?,
        tool: String,
    ): Boolean {
        val pattern = matcher?.trim().orEmpty()
        return when {
            pattern.isEmpty() || pattern == "*" -> true
            pattern.none { it in REGEX_CHARS } -> pattern == tool
            else -> compile(pattern).containsMatchIn(tool)
        }
    }

    private fun compile(pattern: String): Regex =
        try {
            Regex(pattern)
        } catch (e: IllegalArgumentException) {
            throw ExtException("invalid matcher regex `$pattern`: ${e.message}", e)
        }

    /** A finished run as a verdict: exit 0 reads stdout, exit 2 blocks with stderr as its reason, else it failed. */
    public fun outcome(run: HookRun): HookOutcome {
        val stderr = run.stderr.trim()
        return when (run.code) {
            0 -> verdict(run.stdout)
            BLOCK_EXIT -> HookOutcome.Block(stderr.ifEmpty { BLOCKED })
            null -> HookOutcome.Failed("stopped: $stderr")
            else -> HookOutcome.Failed("exit ${run.code}: $stderr")
        }
    }

    /**
     * Exit-0 stdout: JSON with `continue: false`, `decision: "block"`, `permissionDecision: "deny"`, `updatedInput`
     * or `additionalContext`; anything else, plain text included, continues.
     */
    public fun verdict(stdout: String): HookOutcome {
        val value = parse(stdout.trim()) ?: return HookOutcome.Continue
        val specific = value["hookSpecificOutput"] as? JsonObject ?: JsonObject(emptyMap())
        val blocked = blockReason(value, specific)
        val updated = specific["updatedInput"] ?: value["updatedInput"]
        val context = text(specific, "additionalContext") ?: text(value, "additionalContext").orEmpty()
        return if (blocked != null) {
            HookOutcome.Block(blocked)
        } else {
            withContext(updated?.let { HookOutcome.Modify(it) } ?: HookOutcome.Continue, context)
        }
    }

    // A block without a reason of its own still blocks.
    private fun blockReason(
        value: JsonObject,
        specific: JsonObject,
    ): String? =
        when {
            (value["continue"] as? JsonPrimitive)?.booleanOrNull == false -> {
                text(value, "stopReason") ?: text(value, "reason") ?: BLOCKED
            }

            text(value, "decision") == "block" || text(specific, "permissionDecision") == "deny" -> {
                text(value, "reason") ?: text(specific, "permissionDecisionReason") ?: BLOCKED
            }

            else -> {
                null
            }
        }

    /**
     * Joins [context] to [verdict] as `additional_context`, which the core appends to what the model sees: a plain
     * continue becomes a modify carrying only the context, a modified prompt keeps its text beside it.
     */
    public fun withContext(
        verdict: HookOutcome,
        context: String,
    ): HookOutcome {
        if (context.isEmpty()) return verdict
        val input =
            when (verdict) {
                HookOutcome.Continue -> {
                    buildJsonObject { put(CONTEXT, context) }
                }

                is HookOutcome.Modify -> {
                    joined(verdict.input, context)
                }

                else -> {
                    null
                }
            }
        return input?.let { HookOutcome.Modify(it) } ?: verdict
    }

    private fun joined(
        input: JsonElement,
        context: String,
    ): JsonElement? =
        when {
            input is JsonPrimitive && input.isString -> {
                buildJsonObject {
                    put("prompt", input.content)
                    put(CONTEXT, context)
                }
            }

            input is JsonObject -> {
                val earlier = text(input, CONTEXT)
                JsonObject(input + (CONTEXT to JsonPrimitive(earlier?.let { "$it\n$context" } ?: context)))
            }

            else -> {
                null
            }
        }

    private fun text(
        value: JsonObject,
        key: String,
    ): String? = (value[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun parse(text: String): JsonObject? =
        try {
            CoxJson.parseToJsonElement(text) as? JsonObject
        } catch (_: SerializationException) {
            null
        }
}
