package cox.protocol

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * What one cox process on a workspace is doing right now: the record the session assembly writes under
 * `<cox home>/presence/` and every other session of the same project reads, `/agents` among them. The JSON is the
 * archive's byte for byte, so a record either side wrote reads on the other.
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
public data class Presence(
    /** The session writing the record. */
    public val session: SessionId,
    /** Its process id; informational, since the heartbeat decides liveness. */
    public val pid: Long,
    /** Where it started. */
    public val cwd: String,
    /** The workspace it shares with the others: the main checkout, else the git root, else [cwd]. */
    public val project: String,
    /** What it is doing. */
    public val status: PresenceStatus,
    /** Turns started so far by this process. */
    public val turn: Int,
    /** Paths its `edit` and `write` calls changed, newest last. */
    public val touched: List<String>,
    /** Unix seconds of the last heartbeat. */
    public val updated: Long,
    /** The worktree it runs in; absent for a session on the main checkout and in older records. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) public val worktree: String? = null,
)

/** A session's state as the other sessions see it. */
@Serializable
public enum class PresenceStatus {
    /** A turn is running. */
    @SerialName("active")
    ACTIVE,

    /** Parked on an approval its user has not answered. */
    @SerialName("waiting")
    WAITING,

    /** Between turns. */
    @SerialName("idle")
    IDLE,

    /** No heartbeat for a while: the process probably died mid-work, with what it was editing left as it was. */
    @SerialName("stopped")
    STOPPED,
}
