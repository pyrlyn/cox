package cox.core

import cox.protocol.Event
import cox.protocol.HookEvent
import cox.protocol.HookOutcome
import cox.protocol.Level
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * The one place the core asks the session's hooks (the archive's `cox-core/src/hooks.rs`). The runner is a
 * [cox.protocol.Hook] the session assembly installs, the user's shell hooks and plugin hooks chained; the core never
 * starts a process. A hook that fails to run is a warning and the call goes on while `hooks.fail_open` is set, and a
 * block otherwise (D14).
 */
internal class HookSite(
    private val live: Live,
) {
    private val setup = live.setup

    /** Runs [event] with the common fields plus [extra], whatever the runner says it listens for. */
    suspend fun fire(
        event: HookEvent,
        extra: JsonObject = EMPTY,
    ): HookOutcome {
        // `hooks.enabled` turns the user's shell hooks off where they are read; a plugin's hooks are granted instead.
        val runner = setup.hook ?: return HookOutcome.Continue
        val payload =
            buildJsonObject {
                put("session_id", live.id.value)
                put("cwd", setup.cwd)
                put("hook_event_name", event.hookName)
                extra.forEach { (key, value) -> put(key, value) }
            }
        return settle(event, runner.run(event, payload))
    }

    /**
     * [fire] only when a hook listens: the observe-only trigger points (session start, a failed turn) would be noise
     * to a runner that did not ask for them.
     */
    suspend fun fireIfWanted(
        event: HookEvent,
        extra: JsonObject = EMPTY,
    ): HookOutcome = if (setup.hook?.interested(event) == true) fire(event, extra) else HookOutcome.Continue

    // The first turn is the first moment the session is used, so `SessionStart` fires then, once; what a hook adds
    // rides in every later request's volatile block.
    suspend fun sessionStart() {
        val source = live.dial { startup.also { startup = null } } ?: return
        val outcome = fireIfWanted(HookEvent.SESSION_START, buildJsonObject { put("source", source) })
        val context = (outcome as? HookOutcome.Modify)?.let { promptRewrite("", it.input).second }
        if (context != null) live.dial { startupContext = "$context\n" }
    }

    private suspend fun settle(
        event: HookEvent,
        outcome: HookOutcome,
    ): HookOutcome =
        when {
            outcome !is HookOutcome.Failed -> {
                outcome
            }

            setup.config.hooks.failOpen -> {
                live.emit(Event.Notice(Level.WARN, "hook ${event.hookName} skipped: ${outcome.error}"))
                HookOutcome.Continue
            }

            else -> {
                HookOutcome.Block(outcome.error)
            }
        }

    companion object {
        private val EMPTY = JsonObject(emptyMap())
        private const val PROMPT = "prompt"
        private const val CONTEXT = "additional_context"

        /**
         * What a `UserPromptSubmit` or `SessionStart` modify means: a string replaces the prompt; an object may carry
         * `prompt` and `additional_context`. The context reaches the model and is never shown as the user's words.
         */
        fun promptRewrite(
            text: String,
            input: JsonElement,
        ): Pair<String, String?> =
            when {
                input is JsonPrimitive && input.isString -> {
                    input.content to null
                }

                input is JsonObject -> {
                    val prompt = (input[PROMPT] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: text
                    val context = (input[CONTEXT] as? JsonPrimitive)?.takeIf { it.isString }?.content
                    prompt to context?.takeIf { it.isNotEmpty() }
                }

                else -> {
                    text to null
                }
            }

        /**
         * The tool input a `PreToolUse` modify carries. A hook's `additionalContext` rides in the same object as
         * `additional_context`, which is not a field of the tool: it is dropped, and a modify that only carried it
         * leaves the input as it was. The archive passed the key on to the tool.
         */
        fun toolInput(input: JsonElement): JsonElement? {
            if (input !is JsonObject || CONTEXT !in input) return input
            val rest = JsonObject(input - CONTEXT)
            return rest.takeIf { it.isNotEmpty() }
        }
    }
}
