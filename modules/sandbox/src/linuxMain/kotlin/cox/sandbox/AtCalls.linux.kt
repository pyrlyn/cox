package cox.sandbox

import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.cstr
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.readBytes
import platform.linux.SYS_mkdirat
import platform.linux.SYS_newfstatat
import platform.linux.SYS_openat
import platform.linux.SYS_renameat
import platform.linux.SYS_unlinkat
import platform.posix.PATH_MAX
import platform.posix.readlink
import platform.posix.stat
import platform.posix.syscall

/** `AT_SYMLINK_NOFOLLOW` from `<fcntl.h>`, which the bundled library leaves out with the *at wrappers. */
private const val AT_SYMLINK_NOFOLLOW = 0x100

// The bundled Linux platform library leaves out glibc's *at wrappers, so they are reached through syscall(2), which
// returns -1 and sets errno exactly as the wrappers do. Every argument goes as a long: a variadic int leaves the upper
// half of its register undefined.

// readlink neither terminates nor signals truncation, so a result that fills the buffer may be cut short and fails
// closed. A missing /proc (some containers) fails closed too.
@OptIn(ExperimentalForeignApi::class)
internal actual fun openedPath(fd: Int): String? =
    memScoped {
        val buffer = allocArray<ByteVar>(PATH_MAX)
        val length = readlink("/proc/self/fd/$fd", buffer, PATH_MAX.toULong())
        if (length < 0 || length >= PATH_MAX) null else buffer.readBytes(length.toInt()).decodeToString()
    }

@OptIn(ExperimentalForeignApi::class)
internal actual fun openAt(
    dir: Int,
    name: String,
    flags: Int,
    mode: Int,
): Int =
    memScoped {
        syscall(SYS_openat.toLong(), dir.toLong(), name.cstr.ptr, flags.toLong(), mode.toLong()).toInt()
    }

// On x86_64 glibc's struct stat is the kernel's, so newfstatat fills it as fstatat would.
@OptIn(ExperimentalForeignApi::class)
internal actual fun statAt(
    dir: Int,
    name: String,
): FileInfo? =
    memScoped {
        val info = alloc<stat>()
        val result =
            syscall(SYS_newfstatat.toLong(), dir.toLong(), name.cstr.ptr, info.ptr, AT_SYMLINK_NOFOLLOW.toLong())
        if (result != 0L) {
            null
        } else {
            val modified = info.st_mtim.tv_sec * NANOS_PER_SECOND + info.st_mtim.tv_nsec
            FileInfo(kindOfMode(info.st_mode.toInt()), info.st_size, modified)
        }
    }

@OptIn(ExperimentalForeignApi::class)
internal actual fun mkdirAt(
    dir: Int,
    name: String,
    mode: Int,
): Int =
    memScoped {
        syscall(SYS_mkdirat.toLong(), dir.toLong(), name.cstr.ptr, mode.toLong()).toInt()
    }

@OptIn(ExperimentalForeignApi::class)
internal actual fun renameAt(
    dir: Int,
    from: String,
    to: String,
): Int =
    memScoped {
        syscall(SYS_renameat.toLong(), dir.toLong(), from.cstr.ptr, dir.toLong(), to.cstr.ptr).toInt()
    }

@OptIn(ExperimentalForeignApi::class)
internal actual fun unlinkAt(
    dir: Int,
    name: String,
): Int =
    memScoped {
        syscall(SYS_unlinkat.toLong(), dir.toLong(), name.cstr.ptr, 0L).toInt()
    }
