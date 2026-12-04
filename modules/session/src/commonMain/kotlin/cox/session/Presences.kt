package cox.session

import cox.protocol.CoxJson
import cox.protocol.Presence
import cox.protocol.PresenceStatus
import cox.protocol.SessionId
import cox.protocol.ToolCall
import kotlinx.io.files.Path
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * The presence records: one small JSON file per live session under `<cox home>/presence/`, so the sessions of one
 * workspace can tell each other what they are doing and which files are mid-edit.
 */
public object Presences {
    /**
     * Seconds without a heartbeat before a record reads as stopped. Heartbeats ride on the session's events, so a
     * long stream with no tool call looks stopped after this, as it did in the archive.
     */
    public const val STALE_SECS: Long = 600

    /** A day: records silent for this long are leftovers of a killed process, and a reader deletes them. */
    public const val SWEEP_SECS: Long = 86_400

    private const val KEEP_TOUCHED = 12
    private const val SUFFIX = ".json"
    private const val PATH = "path"
    private val EDITS = setOf("edit", "write")

    /** The folder the records of the cox [home] live in. */
    public fun dir(home: Path): Path = Path(home, "presence")

    /**
     * Every other session of [project], newest heartbeat first. One silent for [STALE_SECS] reads as stopped; one
     * silent for [SWEEP_SECS] is deleted. The records are other processes' output: one that does not parse is
     * skipped.
     */
    public fun others(
        files: PresenceFiles,
        project: String,
        me: SessionId,
        now: Long,
    ): List<Presence> =
        files
            .names()
            .filter { it.endsWith(SUFFIX) }
            .mapNotNull { live(files, it, now) }
            .filter { it.session != me && it.project == project }
            .map { if (now - it.updated > STALE_SECS) it.copy(status = PresenceStatus.STOPPED) else it }
            .sortedByDescending { it.updated }

    internal fun name(session: SessionId): String = "$session$SUFFIX"

    internal fun encode(record: Presence): ByteArray =
        CoxJson.encodeToString(Presence.serializer(), record).encodeToByteArray()

    /** [touched] with [path] moved to the end, keeping the newest few. */
    internal fun touch(
        touched: List<String>,
        path: String,
    ): List<String> = (touched - path + path).takeLast(KEEP_TOUCHED)

    /** The path an `edit` or `write` call names, as the model wrote it; `null` for any other call. */
    internal fun editedPath(call: ToolCall): String? {
        if (call.name !in EDITS) return null
        val path = (call.input as? JsonObject)?.get(PATH) as? JsonPrimitive
        return path?.takeIf { it.isString }?.content
    }

    private fun live(
        files: PresenceFiles,
        name: String,
        now: Long,
    ): Presence? {
        val record = files.read(name)?.let(::decode)
        val swept = record != null && now - record.updated > SWEEP_SECS
        if (swept) files.remove(name)
        return record.takeUnless { swept }
    }

    // A serialization failure is an IllegalArgumentException, and so is an id that is not a ULID.
    private fun decode(bytes: ByteArray): Presence? =
        try {
            CoxJson.decodeFromString(Presence.serializer(), bytes.decodeToString())
        } catch (_: IllegalArgumentException) {
            null
        }
}
