package cox.store

import cox.protocol.StoreError
import cox.protocol.StoreException
import cox.store.db.CoxDatabase
import cox.store.testkit.readBytes
import cox.store.testkit.withHome
import cox.store.testkit.withStore
import cox.store.testkit.writeBytes
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class OpeningTest {
    @Test
    fun openCreatesTheFoldersAndTheFile() =
        withHome { home ->
            withStore(home) {}
            for (name in listOf("cox.db", "sessions", "archive", "logs", "projects", "cassettes")) {
                assertTrue(SystemFileSystem.exists(Path(home, name)), name)
            }
        }

    /** Ported from `migrations_are_idempotent`. */
    @Test
    fun reopeningMigratesNothing() =
        withHome { home ->
            withStore(home) {}
            val version = withStore(home) { it.connection.pragmaRows("user_version").single() }
            assertEquals(CoxDatabase.Schema.version.toString(), version)
        }

    /** Ported from `older_binary_refuses_newer_schema` (T37.36): both versions are named, nothing is migrated. */
    @Test
    fun anOlderBinaryRefusesANewerSchema() =
        withHome { home ->
            withStore(home) { it.connection.pragma("user_version = $FUTURE_VERSION") }
            val error = assertFailsWith<StoreException> { SqliteStore.open(home) }.error
            assertEquals(StoreError.SchemaNewer("$FUTURE_VERSION", "${CoxDatabase.Schema.version}"), error)
        }

    /**
     * Ported from `damaged_store_file_is_refused_on_open` (T69.4): a damaged page passes the switch to WAL, which
     * reads only the header, and must be refused by the check before any migration writes to the file.
     */
    @Test
    fun aDamagedFileIsRefusedOnOpen() =
        withHome { home ->
            val db = damagedStore(home)
            val error = assertFailsWith<StoreException> { SqliteStore.open(home) }.error
            assertEquals(StoreError.Corrupt(db.toString()), error)
        }

    /**
     * Ported from `check_past_its_budget_is_skipped_and_open_goes_on`: the limit bounds the wait, it is not a
     * verdict on the file. The archive bounded the check by time; here a file past the size limit is not checked.
     */
    @Test
    fun aFilePastTheCheckLimitOpensUnchecked() =
        withHome { home ->
            damagedStore(home)
            SqliteStore.open(home, quickCheckLimitBytes = 0).close()
        }

    /** A store with enough pages to damage one past the header, damaged and closed; returns its file. */
    private suspend fun damagedStore(home: Path): Path {
        withStore(home) { store ->
            store.connection.immediate { db ->
                repeat(FILLER_SESSIONS) { db.sessionsQueries.insert("s$it", "", "", "/w", "", null, null, "", null) }
            }
        }
        val db = Path(home, "cox.db")
        val bytes = readBytes(db)
        bytes.fill(DAMAGE, fromIndex = PAGE, toIndex = 2 * PAGE)
        writeBytes(db, bytes)
        return db
    }

    private companion object {
        const val FUTURE_VERSION = 99
        const val PAGE = 4096
        const val FILLER_SESSIONS = 200
        const val DAMAGE: Byte = -1
    }
}
