package cox.acp

import cox.jsonrpc.ClosedException
import cox.jsonrpc.Peer
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** How to reach the client on behalf of one ACP session: every proxy tool of that session calls back through it. */
public class ClientLink internal constructor(
    private val peer: Peer,
    /** The ACP session these calls belong to. */
    public val session: String,
    /** The session's working directory, which a relative path is read against. */
    public val cwd: String,
) {
    /** Sends [method] to the client for this session and waits for its result. */
    internal suspend fun request(
        method: String,
        fields: JsonObjectBuilder.() -> Unit = {},
    ): JsonElement =
        peer.request(
            method,
            buildJsonObject {
                put("sessionId", session)
                fields()
            },
        )

    /** Sends one `session/update`; `false` once the client is gone. */
    internal suspend fun send(update: JsonObject): Boolean =
        try {
            peer.notify(
                Methods.SESSION_UPDATE,
                buildJsonObject {
                    put("sessionId", session)
                    put("update", update)
                },
            )
            true
        } catch (_: ClosedException) {
            false
        }
}
