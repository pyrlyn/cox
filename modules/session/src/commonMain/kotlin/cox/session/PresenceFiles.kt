package cox.session

import kotlinx.io.files.Path
import kotlin.time.Clock

/**
 * The folder of presence records, one file per live session. None of these throws: a record is bookkeeping, so a
 * full disk or a read-only home loses it and never stops a turn.
 */
public interface PresenceFiles {
    /** The names of the files in the folder; empty when there is no folder. */
    public fun names(): List<String>

    /** The bytes of [name], or `null` when it cannot be read. */
    public fun read(name: String): ByteArray?

    /** Replaces [name] whole, so a reader in another process never sees half a record; creates the folder. */
    public fun write(
        name: String,
        bytes: ByteArray,
    )

    /** Removes [name]; a missing file is fine. */
    public fun remove(name: String)
}

/** How this machine keeps presence records: the folder under a cox home, this process's id and the time. */
public class PresenceParts(
    /** The id the records name this process by. */
    public val pid: Long,
    /** The record folder of the cox home it is given. */
    public val files: (home: Path) -> PresenceFiles,
    /** Stamps each heartbeat and judges the others' age. */
    public val clock: Clock = Clock.System,
)
