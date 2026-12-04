package cox.app

import cox.protocol.SessionId
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.nullable
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonElement

/**
 * A call's result, named as the call: `{"kind":…,"value":…}`. A payload whose type belongs to a part of the app core
 * not ported yet (blocks, patches, completions, changes, the plan, plugin canvases, inbox items) is carried as the
 * JSON the FFI exports, which is also all the archive's schema pinned of it.
 */
@Serializable(with = ReplySerializer::class)
public sealed interface Reply {
    public data class Hello(
        public val info: HostInfo,
    ) : Reply

    public data class Projects(
        public val projects: List<Project>,
    ) : Reply

    public data class Sessions(
        public val sessions: List<SessionEntry>,
    ) : Reply

    public data class Search(
        public val hits: List<SearchHit>,
    ) : Reply

    @Serializable
    public data class Opened(
        public val session: SessionId,
        public val blocks: List<JsonElement>,
        public val warnings: List<String>,
    ) : Reply

    /** A fork or handoff answers with its child, already open here. */
    @Serializable
    public data class Sent(
        public val child: SessionId? = null,
    ) : Reply

    public data class Snapshot(
        public val blocks: List<JsonElement>,
    ) : Reply

    public data class Expand(
        public val text: String,
    ) : Reply

    public data class Complete(
        public val completions: List<JsonElement>,
    ) : Reply

    public data class Changes(
        public val changes: JsonElement,
    ) : Reply

    public data class Plan(
        public val items: List<JsonElement>,
    ) : Reply

    /** Whether the session's plugins granted the action's command. */
    public data class Acted(
        public val granted: Boolean,
    ) : Reply

    public data class Canvases(
        public val canvases: List<JsonElement>,
    ) : Reply

    /** A `show_canvas` or `hide_canvas` took effect. */
    public data object Shown : Reply

    public data class CanvasAttach(
        public val attach: JsonElement?,
    ) : Reply

    public data object Closed : Reply

    public data class Inbox(
        public val items: List<JsonElement>,
    ) : Reply
}

private val elements = ListSerializer(JsonElement.serializer())

internal object ReplySerializer : Adjacent<Reply>(
    "cox.app.Reply",
    "kind",
    "value",
    listOf(
        newtype("hello", HostInfo.serializer(), Reply::Hello, Reply.Hello::info),
        newtype("projects", ListSerializer(Project.serializer()), Reply::Projects, Reply.Projects::projects),
        newtype("sessions", ListSerializer(SessionEntry.serializer()), Reply::Sessions, Reply.Sessions::sessions),
        newtype("search", ListSerializer(SearchHit.serializer()), Reply::Search, Reply.Search::hits),
        struct("opened", Reply.Opened.serializer()),
        struct("sent", Reply.Sent.serializer()),
        newtype("snapshot", elements, Reply::Snapshot, Reply.Snapshot::blocks),
        newtype("expand", String.serializer(), Reply::Expand, Reply.Expand::text),
        newtype("complete", elements, Reply::Complete, Reply.Complete::completions),
        newtype("changes", JsonElement.serializer(), Reply::Changes, Reply.Changes::changes),
        newtype("plan", elements, Reply::Plan, Reply.Plan::items),
        newtype("acted", Boolean.serializer(), Reply::Acted, Reply.Acted::granted),
        newtype("canvases", elements, Reply::Canvases, Reply.Canvases::canvases),
        unit("shown", Reply.Shown),
        newtype("canvas_attach", JsonElement.serializer().nullable, Reply::CanvasAttach, Reply.CanvasAttach::attach),
        unit("closed", Reply.Closed),
        newtype("inbox", elements, Reply::Inbox, Reply.Inbox::items),
    ),
)

/** A call's answer: the reply, or the error's text, which the client shows as the FFI's error would be. */
@Serializable(with = OutcomeSerializer::class)
public sealed interface Outcome {
    public data class Ok(
        public val reply: Reply,
    ) : Outcome

    public data class Err(
        public val message: String,
    ) : Outcome
}

internal object OutcomeSerializer : Adjacent<Outcome>(
    "cox.app.Outcome",
    "status",
    "value",
    listOf(
        newtype("ok", ReplySerializer, Outcome::Ok, Outcome.Ok::reply),
        newtype("err", String.serializer(), Outcome::Err, Outcome.Err::message),
    ),
)

/** What `hello` answers: the host a server runs on, as the client shows it and checks it. */
@Serializable
public data class HostInfo(
    /** The server's wire version. */
    public val wire: UInt,
    /** The server's cox version. */
    public val cox: String,
    /** As Rust's `std::env::consts::OS` names it: `macos`, `linux`, `windows`. */
    public val os: String,
    /** As Rust's `std::env::consts::ARCH` names it: `aarch64`, `x86_64`. */
    public val arch: String,
    /** The backend that confines shell commands there, or null when there is none (D7 then forces `on-request`). */
    public val sandbox: String?,
)
