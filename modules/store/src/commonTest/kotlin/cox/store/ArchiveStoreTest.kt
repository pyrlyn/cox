package cox.store

import cox.protocol.ArchiveId
import cox.protocol.ArchivePut
import cox.protocol.CallId
import cox.protocol.SessionId
import cox.protocol.StoreError
import cox.protocol.StoreException
import cox.protocol.contentDigest
import cox.store.testkit.withHome
import cox.store.testkit.withStore
import cox.store.testkit.writeBytes
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class ArchiveStoreTest {
    private val session = SessionId.new()

    private fun put(
        bytes: ByteArray,
        tool: String = "bash",
    ) = ArchivePut(session, CallId.new(), tool, subject = null, bytes = bytes)

    /** Ported from `archive_roundtrip_inline_and_file`. */
    @Test
    fun smallOutputsStayInTheRowAndLargeOnesGoToAFile() =
        withHome { home ->
            withStore(home) { store ->
                val small = store.put(put("hello".encodeToByteArray(), tool = "read"))
                assertContentEquals("hello".encodeToByteArray(), store.get(small))
                assertFalse(SystemFileSystem.exists(Path(home, "archive", small.value)))

                val large = ByteArray(ArchiveStore.INLINE_LIMIT + 1) { LARGE_BYTE }
                val big = store.put(put(large))
                assertContentEquals(large, store.get(big))
                assertTrue(SystemFileSystem.exists(Path(home, "archive", big.value)))
            }
        }

    @Test
    fun anOutputOfExactlyTheLimitStaysInline() =
        withHome { home ->
            withStore(home) { store ->
                val id = store.put(put(ByteArray(ArchiveStore.INLINE_LIMIT)))
                assertFalse(SystemFileSystem.exists(Path(home, "archive", id.value)))
            }
        }

    /** Ported from `archive_get_detects_corrupt_bytes`. */
    @Test
    fun aTamperedFileIsReportedAsDamage() =
        withHome { home ->
            withStore(home) { store ->
                val id = store.put(put(ByteArray(ArchiveStore.INLINE_LIMIT + 1) { TAMPERED_BYTE }))
                val file = Path(home, "archive", id.value)
                writeBytes(file, "tampered".encodeToByteArray())
                val error = runCatchingStore { store.get(id) }
                assertEquals(StoreError.Corrupt(file.toString()), error)
            }
        }

    @Test
    fun aMissingFileIsReportedAsDamage() =
        withHome { home ->
            withStore(home) { store ->
                val id = store.put(put(ByteArray(ArchiveStore.INLINE_LIMIT + 1)))
                SystemFileSystem.delete(Path(home, "archive", id.value))
                assertIs<StoreError.Corrupt>(runCatchingStore { store.get(id) })
            }
        }

    @Test
    fun anUnknownIdIsNotFound() =
        withHome { home ->
            withStore(home) { store ->
                assertEquals(StoreError.NotFound, runCatchingStore { store.get(ArchiveId.new()) })
            }
        }

    @Test
    fun theDigestIsLowercaseHex() {
        assertEquals(
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            contentDigest(ByteArray(0)),
        )
    }

    private companion object {
        const val LARGE_BYTE: Byte = 7
        const val TAMPERED_BYTE: Byte = 9
    }
}

/** The store error [block] fails with; fails the test when it does not. */
internal suspend fun runCatchingStore(block: suspend () -> Unit): StoreError {
    try {
        block()
    } catch (e: StoreException) {
        return e.error
    }
    throw AssertionError("expected a store error")
}
