package cox.protocol

/** One row of a session's checkpoints: what a rewind needs to put one path back as it was. */
public data class CheckpointRow(
    /** The session the change happened in. */
    public val session: SessionId,
    /** The user turn it happened in, from 1. */
    public val turn: Int,
    /** The tool call that made the change; `null` for a turn marker. */
    public val call: CallId?,
    /** The file, absolute. Empty for a turn marker. */
    public val path: String,
    /** What the row holds. */
    public val kind: CheckpointKind,
    /** The archived pre-image; `null` for a created file, a turn marker, or a pre-image too large to keep. */
    public val archive: ArchiveId?,
)
