package cox.pluginhost

import cox.pluginapi.AbiError
import cox.pluginapi.AbiJson
import cox.pluginapi.CallTarget
import cox.pluginapi.CapabilityLines
import cox.pluginapi.HttpReq
import cox.pluginapi.HttpResp
import cox.pluginapi.ModelCall
import cox.pluginapi.ModelTier
import cox.pluginapi.ToolCallIn
import cox.protocol.CoreError
import cox.protocol.CoxJson
import cox.protocol.ProviderEvent
import cox.protocol.Request
import cox.protocol.Tier
import cox.protocol.ToolOutput
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonElement

/**
 * `cox_invoke_tool`, `cox_model_call` and `cox_http`: the calls that leave the plugin. Each blocks the plugin's
 * worker on the session's seam, as the archive blocked it on the session runtime: the guest is suspended inside its
 * import, so there is nothing else for that worker to run meanwhile.
 */
internal object CallFunctions {
    val HANDLERS: List<Pair<HostImport, Handler>> =
        listOf(
            host("cox_invoke_tool") to ::invokeTool,
            host("cox_model_call") to ::modelCall,
            host("cox_http") to ::http,
        )

    /**
     * A granted tool, run by the session on the model's own path while this plugin's worker blocks on it. So nothing
     * on that path may need this plugin again: the loop waits on `cox_hook`, `cox_decide` and `cox_provider_stream`,
     * a render may only read, and the plugin's own tools and hooks would queue behind this call.
     */
    private fun invokeTool(
        state: HostState,
        export: String,
        argument: JsonElement,
    ): JsonElement {
        if (export !in Exports.MAY_INVOKE) throw Refused(AbiError.NotInThisContext)
        val call = parse(ToolCallIn.serializer(), argument)
        state.require(CapabilityLines.entry(CapabilityLines.INVOKE, call.name))
        if (call.name.startsWith("$TOOL_PREFIX${state.pluginId}$TOOL_SEPARATOR")) {
            failed("a plugin cannot invoke its own tool")
        }
        // Which hooks a call fires depends on the tool (`agent` runs a whole turn), so any hook grant could wait on
        // this worker.
        if (CapabilityLines.items(CapabilityLines.HOOKS, state.granted).isNotEmpty()) {
            failed("a plugin that holds hooks cannot invoke tools")
        }
        val invoker = state.services.tools ?: failed("tool calls are not available in this cox")
        val result = blocking(keepsBudget = false) { invoker.invoke(state.pluginId, call.name, call.input) }
        val output = ToolOutput(text = result.visible, isError = !result.ok, diff = result.diff, structured = null)
        return CoxJson.encodeToJsonElement(ToolOutput.serializer(), output)
    }

    /** One model call, at the tier asked but never above the grant, through the router and the budget gate. */
    private fun modelCall(
        state: HostState,
        export: String,
        argument: JsonElement,
    ): JsonElement {
        state.outsideRender(export)
        val granted =
            when {
                CapabilityLines.MODEL_CODE in state.granted -> Tier.CODE
                CapabilityLines.MODEL_CHEAP in state.granted -> Tier.CHEAP
                else -> throw Refused(AbiError.NotGranted(CapabilityLines.MODEL_CHEAP))
            }
        val call = parse(ModelCall.serializer(), argument)
        val requested =
            when (val target = call.target) {
                is CallTarget.Tier -> if (target.tier == ModelTier.Code) Tier.CODE else Tier.CHEAP

                // From inside an export the plugin's one worker is busy, so its own `cox_provider_stream` could never
                // run: a decision's call-out is the way there.
                is CallTarget.Own -> throw Refused(AbiError.NotInThisContext)
            }
        // `Tier`'s order is cost order, so the cheaper of the two is the clamp.
        val tier = minOf(requested, granted)
        val request =
            try {
                CoxJson.decodeFromJsonElement(Request.serializer(), call.request)
            } catch (bad: SerializationException) {
                failed("bad request: ${bad.message}")
            } catch (bad: IllegalArgumentException) {
                failed("bad request: ${bad.message}")
            }
        val caller = state.services.models ?: failed("model calls are not available in this cox")
        val events = blocking(keepsBudget = true) { caller.call(state.pluginId, tier, request) }
        return CoxJson.encodeToJsonElement(ListSerializer(ProviderEvent.serializer()), events)
    }

    /** To a granted `net` host from any export but a render, or to the plugin's own provider from its stream. */
    private fun http(
        state: HostState,
        export: String,
        argument: JsonElement,
    ): JsonElement {
        state.outsideRender(export)
        val request = parse(HttpReq.serializer(), argument)
        val target = state.net.target(request.url, inStream = export == Exports.PROVIDER_STREAM)
        val transport = state.services.http ?: failed("http is not available in this cox")
        val response = blocking(keepsBudget = false) { state.net.send(transport, request, target) }
        return AbiJson.encodeToJsonElement(HttpResp.serializer(), response)
    }

    // A seam's own failure reaches the plugin as its text, except a model call's budget refusal, which keeps its
    // kind so a plugin can tell "spent" from "broken", as the archive's `model_call_error` did. A refusal raised
    // inside the call (cox_http's) passes through as it is.
    private fun <T> blocking(
        keepsBudget: Boolean,
        call: suspend () -> T,
    ): T =
        try {
            runBlocking { call() }
        } catch (failure: CoreFailure) {
            if (keepsBudget && failure.error is CoreError.Budget) throw Refused(AbiError.Budget)
            failed(failure.error.describe())
        }

    private const val TOOL_PREFIX = "wasm__"
    private const val TOOL_SEPARATOR = "__"
}
