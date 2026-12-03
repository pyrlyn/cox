package cox.search

/** A tree held in memory: files with bytes and times, directories, and links that are listed but never followed. */
internal class MemoryFiles : SearchFiles {
    private val files = mutableMapOf<String, ByteArray>()
    private val times = mutableMapOf<String, Long>()
    private val dirs = mutableSetOf("/")
    private val others = mutableSetOf<String>()
    val unreadable = mutableSetOf<String>()
    val reads = mutableListOf<String>()

    /** A file holding [text]; a null [nanos] is a time the tree will not tell. */
    fun file(
        path: String,
        text: String,
        nanos: Long? = 0L,
    ): MemoryFiles = bytes(path, text.encodeToByteArray(), nanos)

    fun bytes(
        path: String,
        bytes: ByteArray,
        nanos: Long? = 0L,
    ): MemoryFiles =
        apply {
            dir(path.substringBeforeLast('/'))
            files[path] = bytes
            if (nanos != null) times[path] = nanos
        }

    fun dir(path: String): MemoryFiles =
        apply {
            var at = path
            while (at.isNotEmpty() && dirs.add(at)) at = at.substringBeforeLast('/')
        }

    /** A symlink, or anything else that is not a file or a directory. */
    fun other(path: String): MemoryFiles =
        apply {
            dir(path.substringBeforeLast('/'))
            others += path
        }

    fun root(
        path: String,
        vararg ancestors: String,
    ): SearchRoot = SearchRoot(path, if (path in dirs) SearchKind.DIRECTORY else SearchKind.FILE, ancestors.toList())

    override suspend fun list(dir: String): List<SearchEntry>? {
        if (dir in unreadable || dir !in dirs) return null
        val prefix = if (dir == "/") "/" else "$dir/"
        val kinds =
            files.keys.associateWith { SearchKind.FILE } + dirs.associateWith { SearchKind.DIRECTORY } +
                others.associateWith { SearchKind.OTHER }
        return kinds
            .filterKeys { it.startsWith(prefix) && it.length > prefix.length && '/' !in it.removePrefix(prefix) }
            .map { (path, kind) -> SearchEntry(path.removePrefix(prefix), kind) }
            .sortedWith { a, b -> compareBytes(a.name.encodeToByteArray(), b.name.encodeToByteArray()) }
    }

    override suspend fun read(path: String): ByteArray? {
        reads += path
        return if (path in unreadable) null else files[path]
    }

    override suspend fun modifiedNanos(path: String): Long? = times[path]
}

private fun compareBytes(
    a: ByteArray,
    b: ByteArray,
): Int {
    val differ = (0 until minOf(a.size, b.size)).firstOrNull { a[it] != b[it] }
    return if (differ == null) a.size - b.size else (a[differ].toInt() and 0xFF) - (b[differ].toInt() and 0xFF)
}
