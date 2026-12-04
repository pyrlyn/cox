package cox.store

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import cox.protocol.StoreError
import cox.protocol.StoreException
import cox.store.db.CoxDatabase
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.coroutines.cancellation.CancellationException

/**
 * The store's one SQLite connection. Calls are serialised by a lock: the session loop, parallel tools and the
 * surfaces share it, and SQLite connections are not safe to use from two threads at once.
 */
internal class Connection(
    val driver: SqlDriver,
) {
    val db: CoxDatabase = CoxDatabase(driver)
    private val lock = Mutex()

    /** One statement, or reads that need no transaction. */
    suspend fun <T> use(block: (CoxDatabase) -> T): T = lock.withLock { sql { block(db) } }

    /**
     * A write that reads first or spans statements, under `BEGIN IMMEDIATE`: the write lock is taken before the
     * first read, so another process's commit makes `BEGIN` wait out the busy timeout instead of the read going
     * stale, and the statements commit together or not at all.
     */
    suspend fun <T> immediate(block: (CoxDatabase) -> T): T = lock.withLock { immediateLocked(block) }

    // Any failure, cancellation included, must roll back before it travels on.
    @Suppress("TooGenericExceptionCaught")
    fun <T> immediateLocked(block: (CoxDatabase) -> T): T {
        // SQLDelight's transactions begin DEFERRED, so the IMMEDIATE form is issued here.
        sql { driver.execute(null, "BEGIN IMMEDIATE", 0) }
        val result =
            try {
                sql { block(db) }
            } catch (e: Throwable) {
                // The first failure is the one to report; a failed rollback only rides along with it.
                try {
                    driver.execute(null, "ROLLBACK", 0)
                } catch (rollback: Exception) {
                    e.addSuppressed(rollback)
                }
                throw e
            }
        sql { driver.execute(null, "COMMIT", 0) }
        return result
    }

    /** A `PRAGMA` that sets something: SQLDelight has no form for one. */
    fun pragma(statement: String) {
        sql { driver.execute(null, "PRAGMA $statement", 0) }
    }

    /** The rows of a `PRAGMA` that answers, first column as text. */
    fun pragmaRows(statement: String): List<String> =
        sql {
            driver
                .executeQuery(
                    null,
                    "PRAGMA $statement",
                    { cursor ->
                        val rows = ArrayList<String>()
                        while (cursor.next().value) rows += cursor.getString(0).orEmpty()
                        QueryResult.Value(rows)
                    },
                    0,
                ).value
        }

    fun close() = driver.close()
}

/**
 * Runs a driver call and turns a driver failure into [StoreError.Sqlite]. The drivers throw their own types (the
 * kit's `DbException`, JDBC's `SQLException`), which common code cannot name.
 */
@Suppress("TooGenericExceptionCaught")
internal inline fun <T> sql(block: () -> T): T =
    try {
        block()
    } catch (e: StoreException) {
        throw e
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        throw StoreException(StoreError.Sqlite, e)
    }

/** The driver's own words for a failure, every cause included. */
private fun StoreException.driverText(): String =
    generateSequence(cause) { it.cause }.joinToString(" ") { it.message.orEmpty() }

/** Another connection held the lock past the busy timeout. */
internal val StoreException.locked: Boolean
    get() = driverText().let { "database is locked" in it || "SQLITE_BUSY" in it }

/** SQLite found the file is not a sound database. */
internal val StoreException.damaged: Boolean
    get() = driverText().let { "malformed" in it || "not a database" in it || "SQLITE_CORRUPT" in it }
