package cox.store

import cox.protocol.SessionId
import cox.protocol.SessionRow
import kotlinx.coroutines.test.runTest
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.files.SystemTemporaryDirectory
import kotlinx.io.readByteArray

/** A fresh store home under the system temporary folder, removed with everything in it when the test ends. */
internal fun withHome(test: suspend (Path) -> Unit) =
    runTest {
        val home = Path(SystemTemporaryDirectory, "cox-store-test-${SessionId.new().value}")
        try {
            test(home)
        } finally {
            deleteTree(home)
        }
    }

/** A store opened in [home] for the length of [block]. */
internal suspend fun <T> withStore(
    home: Path,
    block: suspend (SqliteStore) -> T,
): T {
    val store = SqliteStore.open(home)
    try {
        return block(store)
    } finally {
        store.close()
    }
}

/** A session row with only what a test cares about. */
internal fun sessionRow(
    id: SessionId,
    cwd: String = "/tmp",
): SessionRow = SessionRow(id = id, createdAt = "", cwd = cwd, projectSlug = "", rolloutPath = "")

internal fun readBytes(path: Path): ByteArray = SystemFileSystem.source(path).buffered().use { it.readByteArray() }

internal fun writeBytes(
    path: Path,
    bytes: ByteArray,
) {
    SystemFileSystem.sink(path).buffered().use { it.write(bytes) }
}

private fun deleteTree(path: Path) {
    val meta = SystemFileSystem.metadataOrNull(path) ?: return
    if (meta.isDirectory) SystemFileSystem.list(path).forEach(::deleteTree)
    SystemFileSystem.delete(path)
}
