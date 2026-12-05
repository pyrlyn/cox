package cox.pluginhost

import cox.pluginapi.AbiError
import cox.pluginapi.CapabilityLines
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive

/** `cox_context`, `cox_output`, `cox_cancelled` and `cox_redraw`: what a plugin reads of the session and its call. */
internal object SessionFunctions {
    val HANDLERS: List<Pair<HostImport, Handler>> =
        listOf(
            host("cox_context") to { state, _, _ -> context(state) },
            host("cox_output") to ::output,
            host("cox_cancelled") to { state, export, _ -> cancelled(state, export) },
            host(REDRAW) to { state, export, _ -> redraw(state, export) },
        )

    /** Allowed inside a render: it only reads. */
    private fun context(state: HostState): JsonElement {
        state.require(CapabilityLines.CONTEXT)
        return state.services.context.snapshot()
    }

    private fun output(
        state: HostState,
        export: String,
        argument: JsonElement,
    ): JsonElement {
        state.inToolCall(export)
        val line = parse(String.serializer(), argument)
        state.tool.value
            ?.output
            ?.invoke(line)
        return JsonNull
    }

    private fun cancelled(
        state: HostState,
        export: String,
    ): JsonElement {
        state.inToolCall(export)
        // No bound call means its caller already gave up on it.
        val slot = state.tool.value ?: return JsonPrimitive(true)
        return JsonPrimitive(slot.cancelled())
    }

    /**
     * The archive declared `cox_redraw` and never served it, so without a [HostServices.redraw] sink it answers what
     * the archive answered. With one it needs a `ui.` line or `desktop.canvas` (the SDK's "any `ui` capability"),
     * and is refused inside a render, where marking the plugin's slots dirty would only schedule the render again.
     */
    private fun redraw(
        state: HostState,
        export: String,
    ): JsonElement {
        val sink = state.services.redraw ?: failed("`$REDRAW` is not available in this cox")
        val drawsUi = state.granted.any { it.startsWith(UI_LINE) || it == CapabilityLines.DESKTOP_CANVAS }
        if (!drawsUi) throw Refused(AbiError.NotGranted(CapabilityLines.UI))
        state.outsideRender(export)
        sink()
        return JsonNull
    }

    private const val REDRAW = "cox_redraw"
    private const val UI_LINE = "${CapabilityLines.UI}."
}
