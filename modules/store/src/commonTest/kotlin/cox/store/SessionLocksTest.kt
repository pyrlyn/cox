package cox.store

import cox.protocol.SessionId
import cox.store.testkit.withHome
import cox.store.testkit.withStore
import kotlinx.io.files.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Another process is a second open of the lock file: the OS lock belongs to an open file, so a second open conflicts
 * with the first exactly as another process does, and closing it is what the OS does when that process exits.
 */
class SessionLocksTest {
    private val id = SessionId.new()

    /** Holds [id]'s lock the way another cox process would, its file saying [text]. */
    private fun SqliteStore.holdElsewhere(text: ByteArray): OsFileLock {
        val path = lockPath(id)
        StoreFiles.overwrite(path, text)
        return checkNotNull(tryOsLock(path.toString())) { "free before the test" }
    }

    private fun holderText(holder: Holder) =
        """{"pid":${holder.pid},"surface":"${holder.surface}","since":"${holder.since}"}""".encodeToByteArray()

    /** Ported from `second_opener_gets_session_busy` and `readable_holder_text_is_not_unknown`. */
    @Test
    fun aSecondOpenerIsToldWhoHoldsTheSession() =
        withHome { home ->
            withStore(home) { store ->
                val other = Holder(OTHER_PID, "app", "2026-10-16T00:00:00Z")
                val held = store.holdElsewhere(holderText(other))
                val busy = assertIs<Claim.Busy>(store.claimSession(id, "tui")).holder
                assertEquals(other, busy)
                assertEquals("cox app (pid 4242, since 2026-10-16T00:00:00Z)", busy.toString())
                held.close()
            }
        }

    /** Ported from `lock_released_when_holder_exits`: the OS lock, not the text, decides. */
    @Test
    fun theLockIsFreeOnceItsHolderLetsGo() =
        withHome { home ->
            withStore(home) { store ->
                store.holdElsewhere(holderText(Holder(OTHER_PID, "tui", "t"))).close()
                val lock = assertIs<Claim.Held>(store.claimSession(id, "tui")).lock
                val written = StoreFiles.bytesOrNull(store.lockPath(id))?.decodeToString().orEmpty()
                assertTrue("\"pid\":${currentPid()}" in written, written)
                lock.release()
            }
        }

    /** `claim_path`: any lock file claims as a session's does, as the supervisor's singleton lock uses it. */
    @Test
    fun anyLockFileClaimsAsASessionsDoes() =
        withHome { home ->
            val path = Path(home, "run", "serve.lock")
            val other = Holder(OTHER_PID, "serve", "2026-10-17T00:00:00Z")
            StoreFiles.createDirs(checkNotNull(path.parent))
            StoreFiles.overwrite(path, holderText(other))
            val held = checkNotNull(tryOsLock(path.toString()))
            assertEquals(other, assertIs<Claim.Busy>(claimLockFile(path, "serve")).holder)
            held.close()
            val lock = assertIs<Claim.Held>(claimLockFile(path, "serve")).lock
            val written = StoreFiles.bytesOrNull(path)?.decodeToString().orEmpty()
            assertTrue("\"surface\":\"serve\"" in written, written)
            lock.release()
        }

    /** Ported from `holder_names_another_process_without_claiming`. */
    @Test
    fun theProbeNamesAnotherHolderWithoutClaiming() =
        withHome { home ->
            withStore(home) { store ->
                assertNull(store.sessionHolder(id), "no file yet")
                val held = store.holdElsewhere(holderText(Holder(OTHER_PID, "tui", "t")))
                assertEquals(OTHER_PID, store.sessionHolder(id)?.pid)
                held.close()
                assertNull(store.sessionHolder(id), "released")
                val mine = assertIs<Claim.Held>(store.claimSession(id, "app")).lock
                assertNull(store.sessionHolder(id), "ours is not elsewhere")
                mine.release()
            }
        }

    /** Ported from `claims_in_one_process_share_the_lock`; the last release frees it. */
    @Test
    fun claimsInOneProcessShareTheLock() =
        withHome { home ->
            withStore(home) { store ->
                val first = assertIs<Claim.Held>(store.claimSession(id, "tui")).lock
                val second = assertIs<Claim.Held>(store.claimSession(id, "tui")).lock
                first.release()
                first.release()
                assertNull(tryOsLock(store.lockPath(id).toString()), "one claim still holds it")
                second.release()
                checkNotNull(tryOsLock(store.lockPath(id).toString()), { "the last release frees it" }).close()
            }
        }

    /** Ported from `corrupt_holder_text_is_busy_with_unknown_holder`. */
    @Test
    fun damagedHolderTextIsBusyWithAnUnknownHolder() =
        withHome { home ->
            withStore(home) { store ->
                val texts =
                    listOf(
                        "not json",
                        "",
                        """{"pid":7,"surf""",
                        """{"pid":0,"surface":"x","since":"y"}""",
                        """{"pid":{"n":7},"surface":"x","since":"y"}""",
                        "[1]",
                    ).map { it.encodeToByteArray() } + listOf(byteArrayOf(-1, -2))
                for (text in texts) {
                    val held = store.holdElsewhere(text)
                    val busy = assertIs<Claim.Busy>(store.claimSession(id, "tui")).holder
                    assertTrue(busy.unknown, "${text.decodeToString()}: $busy")
                    assertEquals("another cox process", busy.toString())
                    assertTrue(store.sessionHolder(id)?.unknown == true)
                    held.close()
                }
            }
        }

    /** Ported from `corrupt_text_without_a_lock_does_not_block_the_session`: no pid in a file is trusted. */
    @Test
    fun damagedTextWithoutALockDoesNotBlockTheSession() =
        withHome { home ->
            withStore(home) { store ->
                StoreFiles.createDirs(checkNotNull(store.lockPath(id).parent))
                StoreFiles.overwrite(store.lockPath(id), "garbage".encodeToByteArray())
                assertNull(store.sessionHolder(id))
                assertIs<Claim.Held>(store.claimSession(id, "tui")).lock.release()
            }
        }

    private companion object {
        const val OTHER_PID = 4242L
    }
}
