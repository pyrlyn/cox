package cox.ext

import cox.glob.Utf8Order
import kotlinx.io.IOException
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.readString

/**
 * What a discovery found and what it skipped. Later directories replace an earlier item of the same name, so a
 * project file wins over the home one; [notices] say which files were skipped and why, one line each.
 */
public data class Found<T>(
    public val items: List<T>,
    public val notices: List<String> = emptyList(),
)

// The file reads every loader shares. None of them throws: an extension file that cannot be read is absent, and the
// loader that wanted it says so in a notice where the archive did.
internal object Disk {
    fun text(path: Path): String? =
        try {
            if (isFile(path)) SystemFileSystem.source(path).buffered().use { it.readString() } else null
        } catch (_: IOException) {
            null
        }

    fun isFile(path: Path): Boolean = metadata(path)?.isRegularFile == true

    fun isDirectory(path: Path): Boolean = metadata(path)?.isDirectory == true

    // Linux answers a stat below a regular file with ENOTDIR, which kotlinx-io throws instead of reporting absent.
    private fun metadata(path: Path) =
        try {
            SystemFileSystem.metadataOrNull(path)
        } catch (_: IOException) {
            null
        }

    /** The real path behind [path], every symlink followed; `null` when it does not exist. */
    fun canonical(path: Path): Path? =
        try {
            SystemFileSystem.resolve(path)
        } catch (_: IOException) {
            null
        }

    /** The entries of [dir] in byte order of their paths; none when it is missing or not a directory. */
    fun list(dir: Path): List<Path> =
        try {
            if (isDirectory(dir)) {
                SystemFileSystem.list(dir).sortedWith(compareBy(Utf8Order) { it.toString() })
            } else {
                emptyList()
            }
        } catch (_: IOException) {
            emptyList()
        }

    /** The `*.md` files directly in [dir]. */
    fun markdown(dir: Path): List<Path> = list(dir).filter { it.name.endsWith(MD) && isFile(it) }

    private const val MD = ".md"
}

/**
 * Reads every file [paths] gives for each of [dirs] with [parse]; a later item of the same name replaces an earlier
 * one, and a file [parse] refuses is a notice naming [kind].
 */
internal fun <T> discoverIn(
    kind: String,
    dirs: List<Path>,
    paths: (Path) -> List<Path>,
    name: (T) -> String,
    parse: (Path) -> T,
): Found<T> {
    val items = mutableListOf<T>()
    val notices = mutableListOf<String>()
    for (dir in dirs) {
        for (path in paths(dir)) {
            try {
                val item = parse(path)
                items.removeAll { name(it) == name(item) }
                items += item
            } catch (e: ExtException) {
                notices += "$kind $path skipped: ${e.message}"
            }
        }
    }
    return Found(items, notices)
}

/** The text of [path], or the reason it cannot be read. */
internal fun readOrThrow(path: Path): String = Disk.text(path) ?: throw ExtException("cannot be read")
