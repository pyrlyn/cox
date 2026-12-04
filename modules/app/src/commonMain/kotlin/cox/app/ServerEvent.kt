package cox.app

import cox.protocol.SessionId
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

/** Pushed by the server, never answered: `{"event":…,"data":…}`. */
@Serializable(with = ServerEventSerializer::class)
public sealed interface ServerEvent {
    /** One coalesced batch of a session's timeline. */
    @Serializable
    public data class Patches(
        public val session: SessionId,
        public val patches: List<JsonElement>,
    ) : ServerEvent

    /** The session's stream ended. */
    @Serializable
    public data class Ended(
        public val session: SessionId,
    ) : ServerEvent

    /** `Host.notify`: a new inbox item and the badge. */
    @Serializable
    public data class Inbox(
        public val item: JsonElement,
        public val badge: UInt,
    ) : ServerEvent

    /** `Host.badge`. */
    @Serializable
    public data class Badge(
        public val badge: UInt,
    ) : ServerEvent

    /** `Host.openUrl`: the client opens it only after the user confirms, and only an `http(s)` URL. */
    @Serializable
    public data class OpenUrl(
        public val url: String,
    ) : ServerEvent

    /** `Host.pluginNotice`: a plugin's desktop notice for the client to post; a button's id comes back as an action. */
    @Serializable
    public data class PluginNotice(
        public val alert: JsonElement,
    ) : ServerEvent

    /** What one draw of a shown canvas changed. The client caps it again, since the wire is a boundary too. */
    @Serializable
    public data class PluginCanvas(
        public val session: SessionId,
        public val update: JsonElement,
    ) : ServerEvent
}

internal object ServerEventSerializer : Adjacent<ServerEvent>(
    "cox.app.ServerEvent",
    "event",
    "data",
    listOf(
        struct("patches", ServerEvent.Patches.serializer()),
        struct("ended", ServerEvent.Ended.serializer()),
        struct("inbox", ServerEvent.Inbox.serializer()),
        struct("badge", ServerEvent.Badge.serializer()),
        struct("open_url", ServerEvent.OpenUrl.serializer()),
        struct("plugin_notice", ServerEvent.PluginNotice.serializer()),
        struct("plugin_canvas", ServerEvent.PluginCanvas.serializer()),
    ),
)
