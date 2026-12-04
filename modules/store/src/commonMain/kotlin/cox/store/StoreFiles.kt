package cox.store

import cox.protocol.StoreError
import cox.protocol.StoreException
import kotlinx.io.IOException
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.readByteArray
import kotlinx.io.writeString

/** The few file operations the store makes; every failure is [StoreError.Io]. */
internal object StoreFiles {
    private const val TEMP_SUFFIX = ".tmp"

    /**
     * Creates [dir] and its parents. Two processes opening a fresh home at once race to create the same folders,
     * and kotlinx-io fails the one that finds a folder made between its check and its own create: a folder that
     * exists afterwards is a success.
     */
    fun createDirs(dir: Path) =
        io {
            try {
                SystemFileSystem.createDirectories(dir, mustCreate = false)
            } catch (e: IOException) {
                if (SystemFileSystem.metadataOrNull(dir)?.isDirectory != true) throw e
            }
        }

    fun exists(path: Path): Boolean = io { SystemFileSystem.exists(path) }

    fun size(path: Path): Long = io { SystemFileSystem.metadataOrNull(path)?.size ?: 0 }

    /** The whole file, or `null` when it does not exist. */
    fun bytesOrNull(path: Path): ByteArray? =
        io {
            if (!SystemFileSystem.exists(path)) return@io null
            SystemFileSystem.source(path).buffered().use { it.readByteArray() }
        }

    /** Replaces the contents of [path] in the same file, for a file whose identity matters (a locked one). */
    fun overwrite(
        path: Path,
        bytes: ByteArray,
    ) = io { SystemFileSystem.sink(path).buffered().use { it.write(bytes) } }

    /** Appends [text] and flushes it to the operating system before returning. */
    fun append(
        path: Path,
        text: String,
    ) = io { SystemFileSystem.sink(path, append = true).buffered().use { it.writeString(text) } }

    /** Writes [bytes] whole or not at all: a reader never sees half a file. */
    fun writeAtomically(
        path: Path,
        bytes: ByteArray,
    ) = io {
        val temp = Path(path.toString() + TEMP_SUFFIX)
        SystemFileSystem.sink(temp).buffered().use { it.write(bytes) }
        SystemFileSystem.atomicMove(temp, path)
    }

    private inline fun <T> io(block: () -> T): T =
        try {
            block()
        } catch (_: IOException) {
            throw StoreException(StoreError.Io)
        }
}
