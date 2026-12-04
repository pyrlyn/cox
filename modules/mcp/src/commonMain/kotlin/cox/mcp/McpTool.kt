package cox.mcp

import cox.jsonrpc.flag
import cox.protocol.Concurrency
import cox.protocol.Risk
import cox.protocol.Tool
import cox.protocol.ToolCx
import cox.protocol.ToolOutput
import cox.protocol.ToolSpec
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/** One server tool as the core sees it: `mcp__<server>__<tool>`. */
internal class McpTool(
    private val client: McpClient,
    private val listed: Listed,
    private val deferred: Boolean,
    private val trust: ToolTrust,
) : Tool {
    /** What the server listed for the tool. */
    class Listed(
        val name: String,
        val description: String,
        val schema: JsonObject,
        val annotations: JsonObject?,
    )

    private val qualified = "mcp__${client.name}__${listed.name}"

    override val spec: ToolSpec
        get() {
            // Annotations are hints from an untrusted server. Only an approved contract may let `readOnlyHint` lower
            // the risk; `destructiveHint` raises it and silence means `WRITE`. A pending or changed contract is
            // `WRITE` even when the server says it is read-only, so the hint cannot skip approval.
            val approved = trust == ToolTrust.APPROVED
            val hinted =
                when {
                    listed.annotations?.flag("readOnlyHint") == true -> Risk.READ_ONLY
                    listed.annotations?.flag("destructiveHint") == true -> Risk.DESTRUCTIVE
                    else -> Risk.WRITE
                }
            val risk = if (approved) hinted else Risk.WRITE
            return ToolSpec(
                name = qualified,
                description = if (approved) listed.description else pendingDescription(client.name),
                inputSchema = listed.schema,
                // Stays deferred until the contract is approved, so the real schema is not in the first tool list.
                deferred = deferred || !approved,
                risk = risk,
                concurrency = if (risk == Risk.READ_ONLY) Concurrency.PARALLEL else Concurrency.EXCLUSIVE,
            )
        }

    override fun subject(input: JsonElement): String = qualified

    override suspend fun call(
        input: JsonElement,
        cx: ToolCx,
    ): ToolOutput =
        if (trust != ToolTrust.APPROVED) {
            ToolOutput(pendingDescription(client.name), isError = true)
        } else {
            client.call(listed.name, input as? JsonObject)
        }
}
