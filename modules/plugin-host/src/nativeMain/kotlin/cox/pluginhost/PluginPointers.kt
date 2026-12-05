package cox.pluginhost

import fs.FsException
import fs.createDirAll
import fs.createNew
import fs.joinPath
import fs.readText
import fs.removeAny
import fs.rename
import fs.syncDir
import kotlinx.io.files.Path

// The pointer files of a user plugin's directory (see PluginFiles.kt for the layout).

/** The pointer file naming the active version. */
public const val CURRENT_POINTER: String = "current"

/** The pointer file naming the one version kept for rollback. */
public const val PREVIOUS_POINTER: String = "previous"

/** The pointer file naming a `cox plugin link` target directory. */
public const val LINK_POINTER: String = "link"

internal const val TMP_SUFFIX = ".tmp"

/** A pointer file's value ([CURRENT_POINTER], [PREVIOUS_POINTER] or [LINK_POINTER]); null when missing or empty. */
public fun readPointer(
    pluginDir: String,
    name: String,
): String? {
    val text =
        try {
            readText(joinPath(pluginDir, name))
        } catch (missing: FsException) {
            if (missing.kind == FsException.Kind.NotFound) return null
            throw missing
        }
    return text.trim().ifEmpty { null }
}

/**
 * Points `<pluginDir>/link` at [src]: discovery prefers it over `current` and reads [src] in place, copying nothing.
 * Linking again repoints it; removing the file falls back to `current`.
 */
public fun linkPackage(
    pluginDir: String,
    src: String,
) {
    writePointer(pluginDir, LINK_POINTER, src)
}

// A temp file plus rename, so a reader sees the old value or the new one, never a torn write.
internal fun writePointer(
    pluginDir: String,
    name: String,
    value: String,
) {
    val dir = Path(pluginDir)
    createDirAll(dir)
    val tmp = joinPath(dir, name + TMP_SUFFIX)
    removeAny(tmp)
    createNew(tmp, value.encodeToByteArray(), durable = true)
    rename(tmp, joinPath(dir, name))
    syncDir(dir)
}
