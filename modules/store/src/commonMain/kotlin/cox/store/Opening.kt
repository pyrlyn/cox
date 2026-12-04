package cox.store

import cox.protocol.StoreError
import cox.protocol.StoreException
import cox.store.db.CoxDatabase
import kotlinx.coroutines.delay
import kotlinx.io.files.Path
import kotlin.time.TimeSource

/** Opening `cox.db`: connection settings, the integrity check and the migrations, in that order. */
internal object Opening {
    /** How long a statement waits for another process's lock before it fails. */
    private const val BUSY_TIMEOUT_MS = 5_000L

    /** How long opening keeps retrying the switch to WAL, and the pause between tries. */
    private const val WAL_RETRY_MS = 5_000L
    private const val WAL_RETRY_PAUSE_MS = 10L

    /**
     * Files up to this size are checked when they open. A larger one opens unchecked: the check reads every page,
     * and a large healthy file must not hold the session up (the archive bounded it by time, which the kit driver
     * cannot interrupt).
     */
    const val QUICK_CHECK_LIMIT_BYTES: Long = 64L * 1024 * 1024

    private const val QUICK_CHECK_OK = "ok"

    suspend fun open(
        file: Path,
        quickCheckLimit: Long,
    ): Connection {
        val connection = connect(file)
        try {
            connection.pragmaRows("busy_timeout = $BUSY_TIMEOUT_MS")
            connection.pragma("foreign_keys = ON")
            enableWal(connection)
            // Before the migrations, so a damaged file is refused before anything is written to it.
            if (StoreFiles.size(file) <= quickCheckLimit) quickCheck(connection, file)
            migrate(connection)
        } catch (e: StoreException) {
            connection.close()
            throw if (e.damaged) StoreException(StoreError.Corrupt(file.toString()), e) else e
        }
        return connection
    }

    /** A failure to open the file at all is [StoreError.Open]; the drivers throw their own types. */
    private fun connect(file: Path): Connection =
        try {
            Connection(openDriver(file.toString()))
        } catch (e: StoreException) {
            throw e
        } catch (
            @Suppress("TooGenericExceptionCaught") e: Exception,
        ) {
            throw StoreException(StoreError.Open, e)
        }

    /**
     * The switch to WAL needs an exclusive lock, and SQLite skips the busy handler when two connections both wait
     * to upgrade, so a second process opening a fresh file at the same moment fails at once. WAL persists in the
     * file, so only the first opens contend, and a short retry is enough.
     */
    private suspend fun enableWal(connection: Connection) {
        val start = TimeSource.Monotonic.markNow()
        while (true) {
            try {
                connection.pragmaRows("journal_mode = WAL")
                return
            } catch (e: StoreException) {
                if (!e.locked || start.elapsedNow().inWholeMilliseconds >= WAL_RETRY_MS) throw e
                delay(WAL_RETRY_PAUSE_MS)
            }
        }
    }

    private fun quickCheck(
        connection: Connection,
        file: Path,
    ) {
        val rows = connection.pragmaRows("quick_check(1)")
        if (rows != listOf(QUICK_CHECK_OK)) throw StoreException(StoreError.Corrupt(file.toString()))
    }

    /**
     * Brings the schema to this binary's version. Reading the version and migrating is a read and then a write, so
     * it runs under `BEGIN IMMEDIATE`: two processes opening an older file at once cannot both migrate it.
     */
    private fun migrate(connection: Connection) {
        val target = CoxDatabase.Schema.version
        connection.immediateLocked {
            val found = connection.pragmaRows("user_version").single().toLong()
            when {
                // A newer cox migrated the file; this one's queries could damage that schema.
                found > target -> {
                    throw StoreException(StoreError.SchemaNewer(found.toString(), target.toString()))
                }

                found == target -> {
                    return@immediateLocked
                }

                else -> {
                    try {
                        sql {
                            if (found == 0L) {
                                CoxDatabase.Schema.create(connection.driver)
                            } else {
                                CoxDatabase.Schema.migrate(connection.driver, found, target)
                            }
                        }
                    } catch (e: StoreException) {
                        throw StoreException(StoreError.Migrate(found.toInt(), target.toInt()), e)
                    }
                    connection.pragma("user_version = $target")
                }
            }
        }
    }
}
