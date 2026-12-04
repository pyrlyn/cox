package cox.sandbox

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UnsafeNumber
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.toKString
import platform.posix.S_IFDIR
import platform.posix.S_IFLNK
import platform.posix.S_IFMT
import platform.posix.S_IFREG
import platform.posix.free
import platform.posix.getenv
import platform.posix.lstat
import platform.posix.realpath
import platform.posix.stat

/**
 * [PathProbe] over the real macOS or Linux filesystem: `realpath(3)`, `stat(2)` following symlinks as `confine`
 * expects, and `$HOME` from the environment. Every call is a blocking system call.
 */
public object PosixPathProbe : PathProbe {
    override val style: PathStyle = PathStyle.POSIX

    @OptIn(ExperimentalForeignApi::class)
    override fun canonicalize(path: String): String? {
        val resolved = realpath(path, null) ?: return null
        return try {
            resolved.toKString()
        } finally {
            free(resolved)
        }
    }

    override fun exists(path: String): Boolean = fileType(path, follow = true) != null

    override fun isDirectory(path: String): Boolean = fileType(path, follow = true) == S_IFDIR

    @OptIn(ExperimentalForeignApi::class)
    override fun home(): String? = getenv("HOME")?.toKString()
}

/** Whether [path] itself is a symlink, not following it. */
internal fun isSymlink(path: String): Boolean = fileType(path, follow = false) == S_IFLNK

/** Whether [path], symlinks followed, is a regular file: how a program the host may start is recognised. */
public fun isRegularFile(path: String): Boolean = fileType(path, follow = true) == S_IFREG

/** The `S_IFMT` bits of [path]'s mode, or null when `stat` (or `lstat` unless [follow]) fails. */
@OptIn(ExperimentalForeignApi::class, UnsafeNumber::class)
private fun fileType(
    path: String,
    follow: Boolean,
): Int? =
    memScoped {
        val info = alloc<stat>()
        val result = if (follow) stat(path, info.ptr) else lstat(path, info.ptr)
        if (result == 0) info.st_mode.convert<Int>() and S_IFMT else null
    }
