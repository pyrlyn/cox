package cox.app

import cox.protocol.SessionId
import kotlinx.serialization.json.JsonElement

/** What the server calls outside any one session: the archive's `App` and its `Workspace`, as the wire uses them. */
public interface AppCore {
    /** What `hello` answers; no session state is read, so a client learns what it reached before it opens anything. */
    public val info: HostInfo

    public suspend fun projects(limit: Long): List<Project>

    public suspend fun sessions(
        project: String,
        limit: Long,
    ): List<SessionEntry>

    public suspend fun search(
        query: String,
        limit: Long,
    ): List<SearchHit>

    /** A new session in [cwd], or [resume]'s with its blocks; [theme] is what code blocks are highlighted with. */
    public suspend fun open(
        cwd: String,
        resume: SessionId?,
        theme: String,
    ): LiveSession

    /** Most urgent first, oldest first within a rank. */
    public fun inbox(): List<JsonElement>
}

/**
 * The app core of this process: the workspace over cox.db and the [host] the platform calls go to. Sessions do not
 * open yet: a live session is the timeline fold and its controller, which come with the terminal UI (K6), and so
 * does the inbox they feed.
 */
public class App(
    public val host: Host,
    private val workspace: Workspace,
    override val info: HostInfo,
) : AppCore {
    override suspend fun projects(limit: Long): List<Project> = workspace.projects(limit)

    override suspend fun sessions(
        project: String,
        limit: Long,
    ): List<SessionEntry> = workspace.sessions(project, limit)

    override suspend fun search(
        query: String,
        limit: Long,
    ): List<SearchHit> = workspace.search(query, limit)

    override suspend fun open(
        cwd: String,
        resume: SessionId?,
        theme: String,
    ): LiveSession = throw AppException(NOT_YET)

    // Only an open session puts an item in the inbox, and none opens here yet.
    override fun inbox(): List<JsonElement> = emptyList()

    private companion object {
        const val NOT_YET =
            "this app server cannot open sessions yet: the timeline a client streams is not ported (K6); " +
                "use `cox run -p` meanwhile"
    }
}
