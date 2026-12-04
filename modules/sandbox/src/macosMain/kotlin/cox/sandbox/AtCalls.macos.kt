package cox.sandbox

import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.toKString
import platform.posix.AT_SYMLINK_NOFOLLOW
import platform.posix.EIO
import platform.posix.F_GETPATH
import platform.posix.MAXPATHLEN
import platform.posix.O_NOFOLLOW
import platform.posix.O_NOFOLLOW_ANY
import platform.posix.close
import platform.posix.fcntl
import platform.posix.fstat
import platform.posix.fstatat
import platform.posix.mkdirat
import platform.posix.open
import platform.posix.renameat
import platform.posix.set_posix_errno
import platform.posix.stat
import platform.posix.unlinkat

// F_GETPATH writes at most MAXPATHLEN bytes, terminator included, and reports the path the descriptor resolves to now.
@OptIn(ExperimentalForeignApi::class)
internal actual fun openedPath(fd: Int): String? =
    memScoped {
        val buffer = allocArray<ByteVar>(MAXPATHLEN)
        if (fcntl(fd, F_GETPATH, buffer) == -1) null else buffer.toKString()
    }

/**
 * The bundled macOS platform library has no `openat`, so it is rebuilt from supported calls: the directory's current
 * real path from `F_GETPATH`, opened with `O_NOFOLLOW_ANY` so that no component can be a symlink, and the result must
 * be the very entry [name] inside [dir] by device and inode. A rename racing in between fails the open with `EIO`
 * instead of handing back another file; an `O_CREAT` that lost such a race may leave an empty file at the directory's
 * old real path, which lay inside the roots when it was read.
 */
internal actual fun openAt(
    dir: Int,
    name: String,
    flags: Int,
    mode: Int,
): Int {
    val base = openedPath(dir) ?: return -1
    // The kernel refuses O_NOFOLLOW alongside O_NOFOLLOW_ANY (EINVAL); the second covers the leaf as well.
    var fd = open("$base/$name", (flags and O_NOFOLLOW.inv()) or O_NOFOLLOW_ANY, mode)
    if (fd >= 0 && !sameEntry(dir, name, fd)) {
        close(fd)
        set_posix_errno(EIO)
        fd = -1
    }
    return fd
}

@OptIn(ExperimentalForeignApi::class)
private fun sameEntry(
    dir: Int,
    name: String,
    fd: Int,
): Boolean =
    memScoped {
        val entry = alloc<stat>()
        val opened = alloc<stat>()
        fstatat(dir, name, entry.ptr, AT_SYMLINK_NOFOLLOW) == 0 &&
            fstat(fd, opened.ptr) == 0 &&
            entry.st_dev == opened.st_dev &&
            entry.st_ino == opened.st_ino
    }

@OptIn(ExperimentalForeignApi::class)
internal actual fun statAt(
    dir: Int,
    name: String,
): FileInfo? =
    memScoped {
        val info = alloc<stat>()
        if (fstatat(dir, name, info.ptr, AT_SYMLINK_NOFOLLOW) != 0) {
            null
        } else {
            val modified = info.st_mtimespec.tv_sec * NANOS_PER_SECOND + info.st_mtimespec.tv_nsec
            FileInfo(kindOfMode(info.st_mode.toInt()), info.st_size, modified)
        }
    }

internal actual fun mkdirAt(
    dir: Int,
    name: String,
    mode: Int,
): Int = mkdirat(dir, name, mode.toUShort())

internal actual fun renameAt(
    dir: Int,
    from: String,
    to: String,
): Int = renameat(dir, from, dir, to)

internal actual fun unlinkAt(
    dir: Int,
    name: String,
): Int = unlinkat(dir, name, 0)
