package cox.store.testkit

import cox.protocol.SessionId
import cox.protocol.SessionRow
import cox.store.SqliteStore
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.runTest
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.files.SystemTemporaryDirectory
import kotlinx.io.readByteArray

/** A fresh store home under the system temporary folder, removed with everything in it when the test ends. */
public fun withHome(test: suspend (Path) -> Unit): TestResult =
    runTest {
        val home = Path(SystemTemporaryDirectory, "cox-store-test-${SessionId.new().value}")
        try {
            test(home)
        } finally {
            deleteTree(home)
        }
    }

/** A store opened in [home] for the length of [block]. */
public suspend fun <T> withStore(
    home: Path,
    now: () -> Long = ticking(),
    block: suspend (SqliteStore) -> T,
): T {
    val store = SqliteStore.open(home, now)
    try {
        return block(store)
    } finally {
        store.close()
    }
}

/**
 * A clock that moves a millisecond on every reading, so rows ordered by time keep the order they were written in
 * without a test sleeping.
 */
public fun ticking(start: Long = TICKING_START): () -> Long {
    var now = start
    return { now++ }
}

/** 2027-01-15, an arbitrary moment past the ledger's tests' cut-offs. */
public const val TICKING_START: Long = 1_800_000_000_000L

/** A session row with only what a test cares about. */
public fun sessionRow(
    id: SessionId,
    cwd: String = "/tmp",
): SessionRow = SessionRow(id = id, createdAt = "", cwd = cwd, projectSlug = "", rolloutPath = "")

public fun readBytes(path: Path): ByteArray = SystemFileSystem.source(path).buffered().use { it.readByteArray() }

public fun writeBytes(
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
