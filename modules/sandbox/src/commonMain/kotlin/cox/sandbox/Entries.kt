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

/** The unsigned value of a byte, for an order that does not depend on the platform's byte signedness. */
private const val BYTE_MASK = 0xFF

/**
 * Names compared in the byte order of their UTF-8 encoding, which is code point order. A directory listing is sorted
 * by it so a walk visits entries in the same order on every target; `String.compareTo` compares UTF-16 units, which
 * puts characters beyond the Basic Multilingual Plane in a different place.
 */
public object Utf8Order : Comparator<String> {
    override fun compare(
        a: String,
        b: String,
    ): Int {
        val left = a.encodeToByteArray()
        val right = b.encodeToByteArray()
        val shared = minOf(left.size, right.size)
        val differ = (0 until shared).firstOrNull { left[it] != right[it] }
        return if (differ == null) {
            left.size.compareTo(right.size)
        } else {
            (left[differ].toInt() and BYTE_MASK).compareTo(right[differ].toInt() and BYTE_MASK)
        }
    }
}
