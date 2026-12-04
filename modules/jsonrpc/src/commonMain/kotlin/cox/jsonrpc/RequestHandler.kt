package cox.jsonrpc

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/** Answers what the far side asks of this end. */
public fun interface RequestHandler {
    /** The result of [method]; an [RpcException] answers with its error instead. */
    public suspend fun handle(
        method: String,
        params: JsonObject?,
    ): JsonElement

    /**
     * Takes the notification [method]. It runs on the reader, so notifications arrive in the order they were sent
     * and nothing else is read meanwhile: hand slow work off. Ignored unless overridden.
     */
    public suspend fun notified(
        method: String,
        params: JsonObject?,
    ) {}
}

internal suspend fun RequestHandler.notified(notification: RpcMessage.Notification) {
    notified(notification.method, notification.params)
}

internal suspend fun RequestHandler.reply(request: RpcMessage.Request): JsonObject =
    try {
        Rpc.result(request.id, handle(request.method, request.params))
    } catch (e: RpcException) {
        Rpc.error(request.id, e.error)
    }
