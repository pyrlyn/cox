package cox.store

import cox.protocol.CoxJson
import cox.protocol.Rollout
import cox.protocol.SessionId
import cox.protocol.StoreError
import cox.protocol.StoreException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.io.files.Path
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlin.time.Clock

/**
 * Who drives a session, as its lock file says. Pid 0 is never a real holder: it is the unknown holder of a lock
 * whose file is empty, damaged or unreadable. The OS lock decided the session is busy; the text only names who.
 */
public data class Holder(
    val pid: Long,
    /** The surface that opened it: `tui`, `plain`, `headless`, `app`. */
    val surface: String,
    /** RFC 3339, when the lock was taken. */
    val since: String,
) {
    /** Whether the lock file could not say who holds the lock. */
    val unknown: Boolean get() = pid == 0L

    override fun toString(): String = if (unknown) "another cox process" else "cox $surface (pid $pid, since $since)"

    internal companion object {
        val UNKNOWN = Holder(0, "", "")
    }
}

/** A claim on a session: the lock, or who holds it in another process. */
public sealed interface Claim {
    public data class Held(
        val lock: SessionLock,
    ) : Claim

    public data class Busy(
        val holder: Holder,
    ) : Claim
}

/** A held session lock. Claims in one process share it; the last [release] (or the process ending) frees it. */
public class SessionLock internal constructor(
    private val path: Path,
) {
    private var released = false

    /** Gives up this claim; releasing twice does nothing. */
    public suspend fun release() {
        if (released) return
        released = true
        SessionLocks.release(path)
    }
}

/**
 * One process drives a session: it holds an OS lock on `sessions/<id>.lock`, beside the rollout. The OS drops the
 * lock when the process exits or crashes, so there is no lease to go stale; the holder written into the file only
 * names it in a refusal. The file is left behind on release: removing it would race a process that has it open.
 */
internal object SessionLocks {
    private val lock = Mutex()

    /** This process's live locks with their claim counts: the OS lock belongs to one open file, not the process. */
    private val held = HashMap<Path, Pair<OsFileLock, Int>>()

    private const val PID = "pid"
    private const val SURFACE = "surface"
    private const val SINCE = "since"

    suspend fun claim(
        path: Path,
        surface: String,
        since: String,
    ): Claim =
        lock.withLock {
            held[path]?.let { (os, count) ->
                held[path] = os to count + 1
                return@withLock Claim.Held(SessionLock(path))
            }
            path.parent?.let { StoreFiles.createDirs(it) }
            val os = osLock(path) ?: return@withLock Claim.Busy(readHolder(path))
            val me =
                JsonObject(
                    mapOf(
                        PID to JsonPrimitive(currentPid()),
                        SURFACE to JsonPrimitive(surface),
                        SINCE to JsonPrimitive(since),
                    ),
                )
            try {
                // In place, never by rename: the lock is on this file, and a new file would be free to anyone.
                StoreFiles.overwrite(path, me.toString().encodeToByteArray())
            } catch (e: StoreException) {
                os.close()
                throw e
            }
            held[path] = os to 1
            Claim.Held(SessionLock(path))
        }

    suspend fun release(path: Path) {
        lock.withLock {
            val (os, count) = held[path] ?: return@withLock
            if (count > 1) {
                held[path] = os to count - 1
            } else {
                held.remove(path)
                os.close()
            }
        }
    }

    /**
     * Who holds [path] in another process, without claiming it: a probe released at once. A lock this process holds
     * is not elsewhere, and a missing file is no holder.
     */
    suspend fun holder(path: Path): Holder? =
        lock.withLock {
            if (path in held || !StoreFiles.exists(path)) return@withLock null
            val probe = osLock(path) ?: return@withLock readHolder(path)
            probe.close()
            null
        }

    private fun osLock(path: Path): OsFileLock? =
        try {
            tryOsLock(path.toString())
        } catch (
            @Suppress("TooGenericExceptionCaught") e: Exception,
        ) {
            throw StoreException(StoreError.Io, e)
        }

    /** Never an error: a held lock is busy whatever its file says, so no damaged text may read as free. */
    private fun readHolder(path: Path): Holder {
        val text =
            (
                try {
                    StoreFiles.bytesOrNull(path)
                } catch (_: StoreException) {
                    null
                }
            )?.decodeToString()
        val json =
            try {
                text?.let { CoxJson.parseToJsonElement(it) as? JsonObject }
            } catch (_: IllegalArgumentException) {
                null
            }

        // A field of the wrong shape is damage like a missing one, never an exception out of a refusal.
        fun field(name: String) = (json?.get(name) as? JsonPrimitive)?.takeIf { it.isString || name == PID }
        val pid = field(PID)?.longOrNull?.takeIf { it > 0 }
        val surface = field(SURFACE)?.contentOrNull
        val since = field(SINCE)?.contentOrNull
        return if (pid == null || surface == null || since == null) Holder.UNKNOWN else Holder(pid, surface, since)
    }
}

/** Claims session [id] for [surface]: the lock, or who holds it in another process. */
public suspend fun SqliteStore.claimSession(
    id: SessionId,
    surface: String,
): Claim = SessionLocks.claim(lockPath(id), surface, timestamp())

/**
 * The same claim on any lock file, so another kind of singleton (the `cox serve` supervisor's `run/serve.lock`) shares
 * the session locks' implementation instead of copying it.
 */
public suspend fun claimLockFile(
    path: Path,
    surface: String,
): Claim = SessionLocks.claim(path, surface, Rollout.timestamp(Clock.System.now().toEpochMilliseconds()))

/** Who drives session [id] in another process; `null` when no other process does. */
public suspend fun SqliteStore.sessionHolder(id: SessionId): Holder? = SessionLocks.holder(lockPath(id))

internal fun SqliteStore.lockPath(id: SessionId): Path = Path(home, SqliteStore.SESSIONS, id.value + ".lock")

/** An exclusive OS lock on an open file; two opens of one path exclude each other, in one process or two. */
internal fun interface OsFileLock {
    fun close()
}

/** Opens [path], creating it, and locks it without waiting; `null` when another open holds the lock. */
internal expect fun tryOsLock(path: String): OsFileLock?

internal expect fun currentPid(): Long
