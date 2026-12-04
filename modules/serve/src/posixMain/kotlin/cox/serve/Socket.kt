@file:OptIn(ExperimentalForeignApi::class, UnsafeNumber::class)

package cox.serve

import cox.protocol.StoreException
import cox.serve.unix.cox_listen_unix
import cox.serve.unix.cox_peer_uid
import cox.serve.unix.cox_sun_path_size
import cox.store.Claim
import cox.store.Holder
import cox.store.SessionLock
import cox.store.claimLockFile
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UIntVar
import kotlinx.cinterop.UnsafeNumber
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.toKString
import kotlinx.cinterop.value
import kotlinx.io.IOException
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import platform.posix.EEXIST
import platform.posix.ENOENT
import platform.posix.S_IFDIR
import platform.posix.S_IFMT
import platform.posix.chmod
import platform.posix.close
import platform.posix.errno
import platform.posix.geteuid
import platform.posix.lstat
import platform.posix.mkdir
import platform.posix.stat
import platform.posix.strerror
import platform.posix.umask
import platform.posix.unlink

// The supervisor's socket and who may reach it (T66.20, docs/design/serve.md D4): COX_HOME/run is ours and
// owner-only, one supervisor holds run/serve.lock, and only that holder replaces a stale serve.sock, bound owner-only.
// Apart from the restart policy because it is the trust boundary: every check here runs before a peer's first line is
// read. Unix only; Windows has no supervisor yet.

private const val RUN = "run"
private const val SOCKET = "serve.sock"
private const val LOCK = "serve.lock"

/** `0700`: the run directory is its owner's alone. */
private const val OWNER_DIR = 0x1C0

/** `0600`: so is the socket. */
private const val OWNER_FILE = 0x180

/** `077`: the group and other bits, which the run directory must not have and the bind's umask clears. */
private const val GROUP_OTHER = 0x3F

/** `07777`: every permission bit, as the refusal shows the mode. */
private const val PERMISSION_BITS = 0xFFF

private const val OCTAL = 8
private const val MODE_DIGITS = 4

/** Why the supervisor's socket could not be set up. */
public sealed class SocketException(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause) {
    /** The socket path does not fit `sun_path`, whose [limit] counts its NUL. */
    public class PathTooLong(
        public val path: Path,
        public val length: Int,
        public val limit: Int,
    ) : SocketException(
            "socket path $path is $length bytes; sun_path holds at most $limit bytes with its NUL, " +
                "and there is no fallback to /tmp. Use a shorter COX_HOME",
        )

    /** The run directory exists but is not private to this user. */
    public class RunDir(
        public val path: Path,
        public val mode: Int,
        public val reason: String,
    ) : SocketException(
            "run directory $path is unsafe: $reason (mode ${mode.toString(OCTAL).padStart(MODE_DIGITS, '0')}); " +
                "it must be a real directory you own with mode 0700",
        )

    /** Another process holds `run/serve.lock`. */
    public class Busy(
        public val holder: Holder,
    ) : SocketException("another supervisor is running: $holder")

    /** The lock file could not be opened or locked. */
    public class Lock(
        cause: Throwable,
    ) : SocketException("could not take the supervisor lock", cause)

    /** A filesystem or socket call failed; [detail] is the OS's reason. */
    public class Io(
        public val op: String,
        public val path: Path,
        detail: String,
        cause: Throwable? = null,
    ) : SocketException("$op $path: $detail", cause)
}

/**
 * A bound supervisor socket. [close] closes it and releases the singleton lock; the socket file stays and is replaced
 * by the next holder.
 */
public class Bound internal constructor(
    /** The listening socket's descriptor. */
    public val fd: Int,
    /** The socket file, `COX_HOME/run/serve.sock`. */
    public val path: Path,
    /** The effective uid every accepted peer is compared with. */
    public val uid: UInt,
    private val lock: SessionLock,
) {
    public suspend fun close() {
        platform.posix.close(fd)
        lock.release()
    }
}

/** Takes the singleton and binds `COX_HOME/run/serve.sock`, owner-only. Throws [SocketException]. */
public suspend fun bind(home: Path): Bound {
    val run = Path(home, RUN)
    val path = Path(run, SOCKET)
    // Before anything is created, so a refusal leaves no trace.
    checkLength(path)
    val uid = ownUid()
    ensureRunDir(home, run, uid)
    val lock = takeLock(Path(run, LOCK))
    try {
        // Only the lock holder gets here, so a leftover file is nobody's.
        if (unlink(path.toString()) != 0 && errno != ENOENT) throw osError("remove", path)
        return Bound(listen(path), path, uid, lock)
    } catch (e: SocketException) {
        lock.release()
        throw e
    }
}

/** The effective uid of this process. */
public fun ownUid(): UInt = geteuid().convert()

/**
 * Whether a peer may attach: only the supervisor's own user. Pure, because a test cannot fake a peer uid; root gets no
 * exception.
 */
public fun admit(
    peer: UInt,
    own: UInt,
): Boolean = peer == own

/**
 * Checks an accepted connection before its first line is read. Credentials that cannot be read refuse it too: the
 * check fails closed.
 */
public fun admitPeer(
    fd: Int,
    own: UInt,
): Boolean =
    memScoped {
        val peer = alloc<UIntVar>()
        cox_peer_uid(fd, peer.ptr) == 0 && admit(peer.value, own)
    }

private fun checkLength(path: Path) {
    val length = path.toString().encodeToByteArray().size
    if (length >= cox_sun_path_size()) throw SocketException.PathTooLong(path, length, cox_sun_path_size())
}

private suspend fun takeLock(path: Path): SessionLock =
    when (
        val claim =
            try {
                claimLockFile(path, "serve")
            } catch (e: StoreException) {
                throw SocketException.Lock(e)
            }
    ) {
        is Claim.Held -> claim.lock
        is Claim.Busy -> throw SocketException.Busy(claim.holder)
    }

/** Binds and listens under umask `077`, then sets the mode too: the check that holds where a bind ignores the umask. */
private fun listen(path: Path): Int {
    // Process-wide, so it is held only around the one call that creates the socket file.
    val saved = umask(GROUP_OTHER.convert())
    val fd = cox_listen_unix(path.toString())
    val failure = if (fd < 0) osError("bind", path) else null
    umask(saved)
    failure?.let { throw it }
    if (chmod(path.toString(), OWNER_FILE.convert()) != 0) {
        val error = osError("chmod", path)
        close(fd)
        throw error
    }
    return fd
}

/**
 * Creates `run` as `0700`, or checks the one there. Checked after creating it too, so a directory another user raced
 * into place is refused.
 */
private fun ensureRunDir(
    home: Path,
    run: Path,
    uid: UInt,
) {
    try {
        SystemFileSystem.createDirectories(home)
    } catch (e: IOException) {
        throw SocketException.Io("create", home, e.message.orEmpty(), e)
    }
    if (mkdir(run.toString(), OWNER_DIR.convert()) != 0 && errno != EEXIST) throw osError("create", run)
    checkRunDir(run, uid)
}

private fun checkRunDir(
    run: Path,
    uid: UInt,
) {
    memScoped {
        val info = alloc<stat>()
        // lstat: a symlink must be seen as one, not followed.
        if (lstat(run.toString(), info.ptr) != 0) throw osError("stat", run)
        val mode = info.st_mode.convert<Int>()
        val reason =
            when {
                mode and S_IFMT != S_IFDIR -> "not a directory (or a symlink)"
                info.st_uid.convert<UInt>() != uid -> "owned by another user"
                mode and GROUP_OTHER != 0 -> "open to group or other"
                else -> null
            }
        reason?.let { throw SocketException.RunDir(run, mode and PERMISSION_BITS, it) }
    }
}

/** The failed call's error in the words Rust's `io::Error` used, so messages match the archive's. */
private fun osError(
    op: String,
    path: Path,
): SocketException.Io {
    val code = errno
    return SocketException.Io(op, path, "${strerror(code)?.toKString()} (os error $code)")
}
