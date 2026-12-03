package cox.core

/** How the calls of one batch may run side by side. */
internal object Schedule {
    private const val SEPARATOR = '/'
    private const val WINDOWS_SEPARATOR = '\\'
    private const val DRIVE_MARK = ':'
    private const val DRIVE_MARK_AT = 1
    private const val HERE = "."
    private const val UP = ".."

    /**
     * [path] made absolute against [cwd] with `.` and `..` folded by name alone, so `x.txt`, `./x.txt` and
     * `d/../x.txt` are one key. The file system is not asked: the file may not exist yet, and the tool still
     * judges the real path when it runs.
     */
    fun lexicalPath(
        cwd: String,
        path: String,
    ): String {
        val whole = if (isAbsolute(path)) path else "$cwd$SEPARATOR$path"
        val parts = ArrayList<String>()
        for (part in whole.split(SEPARATOR, WINDOWS_SEPARATOR)) {
            when (part) {
                "", HERE -> {}

                UP -> {
                    parts.removeLastOrNull()
                }

                else -> {
                    parts += part
                }
            }
        }
        return parts.joinToString(SEPARATOR.toString(), prefix = SEPARATOR.toString())
    }

    private fun isAbsolute(path: String): Boolean =
        path.startsWith(SEPARATOR) ||
            path.startsWith(WINDOWS_SEPARATOR) ||
            path.getOrNull(DRIVE_MARK_AT) == DRIVE_MARK

    /**
     * Splits [items], each with the paths it touches, into groups that may run at the same time. Items that
     * share a path, directly or through a third item, are one group in their original order, so the last write
     * to a file is the one the model asked for last. Groups keep the order of their first item.
     */
    fun <T> groupByPath(items: List<Pair<List<String>, T>>): List<List<T>> {
        val groups = ArrayList<Group<T>>()
        items.forEachIndexed { index, (paths, item) ->
            val linked = groups.filter { group -> paths.any { it in group.paths } }
            val into = linked.firstOrNull() ?: Group<T>().also { groups += it }
            for (other in linked.drop(1)) {
                into.paths += other.paths
                into.members += other.members
                groups -= other
            }
            into.paths += paths
            into.members += index to item
            into.members.sortBy { it.first }
        }
        return groups.map { group -> group.members.map { it.second } }
    }

    private class Group<T> {
        val paths = HashSet<String>()
        val members = ArrayList<Pair<Int, T>>()
    }
}
