package cox.app

import cox.protocol.ArchiveId
import cox.protocol.SessionId
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

/**
 * A client's call, one per method the desktop app calls over the FFI. On the wire it is `{"method":…,"params":…}`.
 * Paths are strings as the client sent them: a Windows path reaches a POSIX server unchanged.
 */
@Serializable(with = CallSerializer::class)
public sealed interface Call {
    /** The first call on a link: what the other end is, so a client can refuse a wire it does not speak. */
    public data object Hello : Call

    @Serializable
    public data class Projects(
        public val limit: Long,
    ) : Call

    @Serializable
    public data class Sessions(
        public val project: String,
        public val limit: Long,
    ) : Call

    @Serializable
    public data class Search(
        public val query: String,
        public val limit: Long,
    ) : Call

    /** A new session in [cwd], or [resume]'s; its patches then stream as `patches` notifications. */
    @Serializable
    public data class Open(
        public val cwd: String,
        public val resume: SessionId? = null,
        public val theme: String,
    ) : Call

    /** [intent] is the FFI's `Intent` as JSON; its type comes with the intent dispatch (K6). */
    @Serializable
    public data class Send(
        public val session: SessionId,
        public val intent: JsonElement,
    ) : Call

    @Serializable
    public data class Snapshot(
        public val session: SessionId,
    ) : Call

    /** A truncated output in full, as `cox expand` prints it. */
    @Serializable
    public data class Expand(
        public val session: SessionId,
        public val archive: ArchiveId,
    ) : Call

    @Serializable
    public data class Complete(
        public val session: SessionId,
        public val token: String,
        public val limit: UInt,
    ) : Call

    @Serializable
    public data class Changes(
        public val session: SessionId,
    ) : Call

    @Serializable
    public data class Plan(
        public val session: SessionId,
    ) : Call

    /** A plugin button or action (`plugin:<id>:<command>`) clicked on the client. */
    @Serializable
    public data class PluginAction(
        public val session: SessionId,
        public val id: String,
    ) : Call

    /** The canvases the session's plugins declared. */
    @Serializable
    public data class Canvases(
        public val session: SessionId,
    ) : Call

    /** The client's pane shows [plugin]'s canvas at this size; what it draws streams as `plugin_canvas`. */
    @Serializable
    public data class ShowCanvas(
        public val session: SessionId,
        public val plugin: String,
        @SerialName("width_pt") public val widthPt: UInt,
        @SerialName("height_pt") public val heightPt: UInt,
    ) : Call

    @Serializable
    public data class HideCanvas(
        public val session: SessionId,
        public val plugin: String,
    ) : Call

    /** A click on a frame; answered with the composer's attachment, if any. */
    @Serializable
    public data class CanvasSelect(
        public val session: SessionId,
        public val plugin: String,
        public val frame: String,
        public val value: String,
    ) : Call

    /** Stops the session's stream and sends `ended`; the session keeps running and folding for `attach`. */
    @Serializable
    public data class Close(
        public val session: SessionId,
    ) : Call

    /** Streams a session this server still holds again, from its snapshot; answered like `open`. */
    @Serializable
    public data class Attach(
        public val session: SessionId,
    ) : Call

    /** Ends the session: its turns stop and what they detached is killed. `close` does not. */
    @Serializable
    public data class End(
        public val session: SessionId,
    ) : Call

    /** The inbox, so a client that attaches sees what arrived while it was away. */
    public data object Inbox : Call
}

internal object CallSerializer : Adjacent<Call>(
    "cox.app.Call",
    "method",
    "params",
    listOf(
        unit("hello", Call.Hello),
        struct("projects", Call.Projects.serializer()),
        struct("sessions", Call.Sessions.serializer()),
        struct("search", Call.Search.serializer()),
        struct("open", Call.Open.serializer()),
        struct("send", Call.Send.serializer()),
        struct("snapshot", Call.Snapshot.serializer()),
        struct("expand", Call.Expand.serializer()),
        struct("complete", Call.Complete.serializer()),
        struct("changes", Call.Changes.serializer()),
        struct("plan", Call.Plan.serializer()),
        struct("plugin_action", Call.PluginAction.serializer()),
        struct("canvases", Call.Canvases.serializer()),
        struct("show_canvas", Call.ShowCanvas.serializer()),
        struct("hide_canvas", Call.HideCanvas.serializer()),
        struct("canvas_select", Call.CanvasSelect.serializer()),
        struct("close", Call.Close.serializer()),
        struct("attach", Call.Attach.serializer()),
        struct("end", Call.End.serializer()),
        unit("inbox", Call.Inbox),
    ),
)
