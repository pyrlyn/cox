package cox.pluginhost

import fs.FsException
import fs.createDirAll
import fs.createNew
import fs.entryKind
import fs.joinPath
import kotlinx.io.files.Path

/**
 * Writes [files] under [dir], which must not exist yet: a new package never overwrites anything (PL§13). Throws
 * [PluginNewException] naming the folder or the file that failed.
 */
public fun writeScaffold(
    dir: String,
    files: List<ScaffoldFile>,
) {
    val root = Path(dir)
    if (entryKind(root) != null) throw PluginNewException("$dir already exists; a new plugin never overwrites")
    for (file in files) {
        val target = joinPath(root, file.path)
        try {
            target.parent?.let(::createDirAll)
            createNew(target, file.content.encodeToByteArray())
        } catch (failed: FsException) {
            throw PluginNewException("$target: ${failed.message}", failed)
        }
    }
}
