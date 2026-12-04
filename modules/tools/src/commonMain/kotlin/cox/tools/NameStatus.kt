package cox.tools

private const val NUL: Byte = 0

// A status, then its path.
private const val FIELDS_PER_ROW = 2

/** One row of `git diff-tree -z --name-status`: the status letter and the path, relative to the root. */
public data class NameStatus(
    /** `A`, `M`, `D` and so on, as git prints it. */
    public val code: Char,
    /** The path as git printed it, relative to the work tree. */
    public val path: String,
)

/** Reads `<status>\0<path>\0…`; a status with no path after it is dropped. */
public fun parseNameStatus(out: ByteArray): List<NameStatus> {
    val fields = ArrayList<String>()
    var start = 0
    for (i in out.indices) {
        if (out[i] == NUL) {
            if (i > start) fields += out.decodeToString(start, i)
            start = i + 1
        }
    }
    if (start < out.size) fields += out.decodeToString(start, out.size)
    return fields
        .chunked(FIELDS_PER_ROW)
        .filter { it.size == FIELDS_PER_ROW && it[0].isNotEmpty() }
        .map { NameStatus(it[0][0], it[1]) }
}
