package cox.search

/** What an entry of a listed directory is. A symbolic link must be [OTHER]: the search never follows one. */
public enum class SearchKind {
    /** A regular file: the only kind a search yields. */
    FILE,

    /** A directory the walk descends into. */
    DIRECTORY,

    /** A symbolic link, a FIFO, a socket, a device: never opened. */
    OTHER,
}

/** One entry directly inside a listed directory. */
public data class SearchEntry(
    /** The entry's name, no directory part. */
    public val name: String,
    /** What the entry itself is. */
    public val kind: SearchKind,
)

/**
 * The tree a search runs over, as the caller lets it be seen. The search never touches a path itself, so the
 * caller decides what may be read; paths are absolute with `/` separators, a listed name joined to its directory.
 *
 * `null` means the entry cannot be read now (gone, refused, swapped for a link): the search skips it instead of
 * failing, as one unreadable file must not hide every other match. A failure that should end the whole search is
 * thrown instead.
 */
public interface SearchFiles {
    /** The entries directly inside [dir], sorted by the UTF-8 bytes of their names, so every target walks alike. */
    public suspend fun list(dir: String): List<SearchEntry>?

    /** The whole file at [path]. */
    public suspend fun read(path: String): ByteArray?

    /** The modification time of [path] in nanoseconds since the Unix epoch. */
    public suspend fun modifiedNanos(path: String): Long?
}

/**
 * Where a search starts. [ancestors] are directories above [path], outermost first, whose `.gitignore` and
 * `.ignore` files still apply below them; the caller lists only those it may read.
 */
public data class SearchRoot(
    /** The directory or file searched. */
    public val path: String,
    /** What [path] is; a lone [SearchKind.FILE] is searched even if an ignore file names it. */
    public val kind: SearchKind,
    /** The directories between the outermost readable one and [path], outermost first. */
    public val ancestors: List<String> = emptyList(),
)

/** A pattern handed to the search that does not compile; [message] is the text the model reads. */
public class SearchPatternException(
    message: String,
    cause: Throwable? = null,
) : IllegalArgumentException(message, cause)

internal fun child(
    dir: String,
    name: String,
): String = if (dir.endsWith('/')) "$dir$name" else "$dir/$name"

internal fun baseName(path: String): String = path.substringAfterLast('/')
