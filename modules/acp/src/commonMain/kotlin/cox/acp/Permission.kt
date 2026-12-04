package cox.acp

import cox.jsonrpc.ClosedException
import cox.jsonrpc.RpcException
import cox.jsonrpc.obj
import cox.jsonrpc.text
import cox.protocol.Decision
import cox.protocol.ToolCall
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

private const val ALLOW = "allow"
private const val ALLOW_ALWAYS = "allow-always"
private const val REJECT = "reject"

private val OPTIONS =
    JsonArray(
        listOf(
            option(ALLOW, "Allow", "allow_once"),
            option(ALLOW_ALWAYS, "Allow always", "allow_always"),
            option(REJECT, "Reject", "reject_once"),
        ),
    )

private fun option(
    id: String,
    name: String,
    kind: String,
): JsonObject =
    buildJsonObject {
        put("optionId", id)
        put("name", name)
        put("kind", kind)
    }

/**
 * `ApprovalRequired` as `session/request_permission` with allow, allow-always and reject. A subagent's ask names it
 * in the title, the one field every client shows. A client that fails to answer denies the call.
 */
internal suspend fun askPermission(
    link: ClientLink,
    call: ToolCall,
    agent: String?,
): Decision {
    val title = if (agent != null) "$agent asks: ${call.name} ${call.subject}" else "${call.name} ${call.subject}"
    val toolCall =
        buildJsonObject {
            put("toolCallId", call.id.toString())
            put("title", title)
            put("status", ToolStatus.PENDING)
        }
    val answer =
        try {
            link.request(Methods.REQUEST_PERMISSION) {
                put("toolCall", toolCall)
                put("options", OPTIONS)
            }
        } catch (_: RpcException) {
            null
        } catch (_: ClosedException) {
            null
        }
    val outcome = (answer as? JsonObject)?.obj("outcome")
    // A cancelled outcome, or an answer that is no outcome at all, selected nothing.
    val selected = outcome?.takeIf { it.text("outcome") == "selected" }?.let { it.text("optionId").orEmpty() }
    return when (selected) {
        null -> Decision.Deny("permission request failed")
        ALLOW -> Decision.Allow
        ALLOW_ALWAYS -> Decision.AllowForSession
        else -> Decision.Deny("rejected by client")
    }
}
