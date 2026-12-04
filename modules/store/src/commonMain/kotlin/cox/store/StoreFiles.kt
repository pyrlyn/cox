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

    fun createDirs(dir: Path) = io { SystemFileSystem.createDirectories(dir, mustCreate = false) }

    fun exists(path: Path): Boolean = io { SystemFileSystem.exists(path) }

    fun size(path: Path): Long = io { SystemFileSystem.metadataOrNull(path)?.size ?: 0 }

    /** The whole file, or `null` when it does not exist. */
    fun bytesOrNull(path: Path): ByteArray? =
        io {
            if (SystemFileSystem.exists(
                    path,
                )
            ) {
                SystemFileSystem.source(path).buffered().use { it.readByteArray() }
            } else {
                null
            }
        }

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
