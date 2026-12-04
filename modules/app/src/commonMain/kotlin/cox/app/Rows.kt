package cox.app

import cox.protocol.SerdeDouble
import cox.store.Holder
import cox.store.SessionInfo
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** One sidebar project: a git root, or a bare working directory outside git. */
@Serializable
public data class Project(
    public val root: String,
    /** The root's last path component. */
    public val name: String,
    public val sessions: Long,
    @SerialName("cost_usd") @Serializable(with = SerdeDouble::class) public val costUsd: Double,
    /** RFC 3339, the newest session's last write. */
    @SerialName("updated_at") public val updatedAt: String,
)

/** A session's ledger columns as the wire names them (the archive's `SessionInfo`). */
@Serializable
public data class SessionSummary(
    public val id: String,
    public val title: String?,
    public val cwd: String,
    @SerialName("created_at") public val createdAt: String,
    @SerialName("updated_at") public val updatedAt: String,
    /** Finished turns. */
    public val turns: Long,
    @SerialName("cost_usd") @Serializable(with = SerdeDouble::class) public val costUsd: Double,
) {
    internal constructor(info: SessionInfo) :
        this(info.id, info.title, info.cwd, info.createdAt, info.updatedAt, info.turns, info.costUsd)
}

/** The process that drives a session, as its lock file names it. */
@Serializable
public data class HolderRow(
    public val pid: Long,
    /** The surface that opened it: `tui`, `plain`, `headless`, `app`. */
    public val surface: String,
    /** RFC 3339, when the lock was taken. */
    public val since: String,
) {
    internal constructor(holder: Holder) : this(holder.pid, holder.surface, holder.since)
}

/** One session row of a project. */
@Serializable
public data class SessionEntry(
    public val info: SessionSummary,
    /** Another process drives it: open it read-only or fork it. */
    @SerialName("held_by") public val heldBy: HolderRow? = null,
    /** The external ACP agent that drove it; null for cox. */
    public val agent: String? = null,
    /** The best-of-n group it was launched in; null until best-of-n is ported. */
    @SerialName("best_of") public val bestOf: String? = null,
)

/** One full-text hit, with the session it belongs to. */
@Serializable
public data class SearchHit(
    public val session: SessionSummary,
    public val turn: Long,
    public val snippet: String,
)
