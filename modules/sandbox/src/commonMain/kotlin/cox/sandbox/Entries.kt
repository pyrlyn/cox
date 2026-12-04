package cox.sandbox

/** What an entry of a directory is, as the entry itself says: a symlink is [SYMLINK] whatever it points at. */
public enum class EntryKind {
    /** A regular file. */
    FILE,

    /** A directory. */
    DIRECTORY,

    /** A symbolic link, never followed to find out more. */
    SYMLINK,

    /** Anything else: a FIFO, a socket, a device. */
    OTHER,
}

/** One entry directly inside a listed directory. */
public data class DirEntry(
    /** The entry's name, no directory part. */
    public val name: String,
    /** What the entry itself is. */
    public val kind: EntryKind,
)

/** The facts about one entry, a symlink at the leaf not followed. */
public data class FileInfo(
    /** What the entry itself is. */
    public val kind: EntryKind,
    /** Its size in bytes as the filesystem reports it (for a symlink, the length of its target). */
    public val size: Long,
    /** Its modification time in nanoseconds since the Unix epoch. */
    public val modifiedNanos: Long,
)
