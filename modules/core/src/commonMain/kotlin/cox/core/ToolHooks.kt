package cox.core

import cox.protocol.HookEvent
import cox.protocol.HookOutcome
import cox.protocol.Tool
import cox.protocol.ToolCall
import cox.protocol.ToolOutput
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** The hooks around one tool call: `PreToolUse` before the permission engine, `PostToolUse` after the call. */
internal class ToolHooks(
    live: Live,
) {
    private val hooks = HookSite(live)

    /** What a `PreToolUse` hook made of [call]: the call the rules judge, or a block. */
    sealed interface Hooked {
        class Judge(
            val call: ToolCall,
        ) : Hooked

        class Blocked(
            val reason: String,
        ) : Hooked
    }

    // `PreToolUse` runs before the permission engine, so a rewritten input is what the rules judge.
    suspend fun pre(
        tool: Tool,
        call: ToolCall,
    ): Hooked {
        val asked =
            buildJsonObject {
                put(TOOL_NAME, call.name)
                put(TOOL_INPUT, call.input)
            }
        return when (val outcome = hooks.fire(HookEvent.PRE_TOOL_USE, asked)) {
            is HookOutcome.Block -> {
                Hooked.Blocked(outcome.reason)
            }

            is HookOutcome.Modify -> {
                Hooked.Judge(HookSite.toolInput(outcome.input)?.let { rerated(tool, call, it) } ?: call)
            }

            else -> {
                Hooked.Judge(call)
            }
        }
    }

    // Informational: the verdict is not applied.
    suspend fun post(
        call: ToolCall,
        output: ToolOutput,
    ) {
        val event = if (output.isError) HookEvent.POST_TOOL_USE_FAILURE else HookEvent.POST_TOOL_USE
        val done =
            buildJsonObject {
                put(TOOL_NAME, call.name)
                put(TOOL_INPUT, call.input)
                put(
                    "tool_response",
                    buildJsonObject {
                        put("text", output.text)
                        put("is_error", output.isError)
                    },
                )
            }
        hooks.fire(event, done)
    }

    // A new input is a new call as far as the rules go: risk, subject and segments change with it.
    private fun rerated(
        tool: Tool,
        call: ToolCall,
        input: JsonElement,
    ): ToolCall =
        call.copy(
            input = input,
            risk = tool.risk(input),
            subject = tool.subject(input),
            segments = tool.segments(input),
        )

    private companion object {
        const val TOOL_NAME = "tool_name"
        const val TOOL_INPUT = "tool_input"
    }
}
