package cox.tui

import cox.protocol.CoxJson
import cox.protocol.PermissionMode
import cox.protocol.SandboxMode
import cox.protocol.jsonNumber
import cox.render.Line
import cox.render.Style
import cox.sanitize.sanitize
import cox.sanitize.truncate
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * `[tui.status_line]`'s stdin: Claude Code's statusline field names where the meaning is the same, so an existing
 * script runs unchanged, plus cox's own modes, branch and busy flag. The runtime adds the session, cwd and version.
 */
internal fun scriptInput(state: State): JsonObject {
    val s = state.status
    return buildJsonObject {
        put(
            "model",
            buildJsonObject {
                put("id", s.model)
                put("display_name", s.model.removePrefix("claude-"))
            },
        )
        put("cost", buildJsonObject { put("total_cost_usd", jsonNumber(s.costUsd)) })
        put(
            "context_window",
            buildJsonObject {
                put("used_percentage", contextPercent(s))
                put("context_window_size", s.contextWindow)
            },
        )
        put("permission_mode", CoxJson.encodeToJsonElement(PermissionMode.serializer(), state.mode))
        put("sandbox_mode", CoxJson.encodeToJsonElement(SandboxMode.serializer(), s.sandbox))
        put("git", buildJsonObject { put("branch", state.git?.branch?.let(::JsonPrimitive) ?: JsonNull) })
        put("busy", s.busy)
    }
}

/** [Ask.StatusLine] when the command is on and its input or the width changed; the runtime debounces. */
internal fun scriptAsk(state: State): Cmd? {
    val script = state.statusScript?.takeIf { it.enabled } ?: return null
    val input = scriptInput(state)
    val next = input.toString() to state.term.first
    return if (script.lastInput == next) {
        null
    } else {
        state.statusScript = script.copy(lastInput = next)
        Cmd.Fetch(Ask.StatusLine(input, next.second))
    }
}

/**
 * The status command's row, its first line cut to [width] and dim; `null`, no row at all, until it printed
 * something. Sanitized again here, whoever sent it.
 */
public fun scriptLine(
    state: State,
    width: Int,
): Line? =
    state.statusScript
        ?.line
        ?.let {
            sanitize(it)
                .lineSequence()
                .firstOrNull()
                .orEmpty()
                .trim()
        }?.takeIf { it.isNotEmpty() }
        ?.let { Line.styled(truncate(it, width, state.glyphs.ellipsis, state.columns), Style(fg = state.theme.dim)) }
