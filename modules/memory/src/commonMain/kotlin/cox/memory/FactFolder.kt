package cox.memory

import kotlinx.io.IOException
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.readString
import kotlinx.io.writeString

/** The fact files in [dir], index excluded, in path order; none when the folder does not exist. */
internal fun factPaths(dir: Path): List<Path> {
    if (SystemFileSystem.metadataOrNull(dir)?.isDirectory != true) return emptyList()
    return SystemFileSystem
        .list(dir)
        .filter { it.name.endsWith(factFile("")) && it.name != INDEX_NAME }
        .filter { SystemFileSystem.metadataOrNull(it)?.isRegularFile == true }
        .sortedBy { it.name }
}

/** The text at [path]; `null` when it cannot be read, which every caller treats as "no such fact". */
internal fun readTextOrNull(path: Path): String? =
    try {
        SystemFileSystem.source(path).buffered().use { it.readString() }
    } catch (_: IOException) {
        null
    }

internal fun writeText(
    path: Path,
    text: String,
) {
    SystemFileSystem.sink(path).buffered().use { it.writeString(text) }
}
