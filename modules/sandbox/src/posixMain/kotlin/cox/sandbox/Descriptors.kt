package cox.sandbox

import cox.protocol.ToolError
import cox.protocol.ToolException
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import platform.posix.EINTR
import platform.posix.ELOOP
import platform.posix.ENOENT
import platform.posix.O_CLOEXEC
import platform.posix.O_NOFOLLOW
import platform.posix.close
import platform.posix.errno
import platform.posix.open
import platform.posix.read
import platform.posix.write

/** How much one `read(2)` asks for, and how much the buffer grows by when a file is larger. */
private const val READ_CHUNK = 65_536

/**
 * Opens [path], a result of `confine`, with [flags] plus `O_NOFOLLOW` and `O_CLOEXEC`, and returns the descriptor.
 * A leaf turned into a symlink fails to open and is [ToolError.Confined]. A swapped parent directory is still
 * followed by the kernel, so the opened descriptor's real path must lie inside the canonical [roots] or it is closed
 * and [ToolError.Confined] is thrown. The check runs after the open: with `O_CREAT` through a swapped parent an empty
 * file can be left outside the roots before the refusal, which is why writes go through [openParent] instead.
 */
internal fun openConfined(
    roots: List<String>,
    path: String,
    flags: Int,
    mode: Int = 0,
): Int {
    val fd = open(path, flags or O_NOFOLLOW or O_CLOEXEC, mode)
    if (fd < 0) throw ToolException(openError(errno, path, roots))
    closeOnFailure(fd) { checkDescriptorInsideRoots(fd, roots) }
    return fd
}

private fun openError(
    code: Int,
    path: String,
    roots: List<String>,
): ToolError =
    when (code) {
        ENOENT -> ToolError.NotFound

        // O_NOFOLLOW on a symlink leaf fails with ELOOP on both Linux and macOS.
        ELOOP -> confined(PathStyle.POSIX, path, roots)

        else -> ToolError.Io
    }

/**
 * Requires what [fd] refers to, a file or a directory, to lie inside the canonical [roots] by its real path. A real
 * path the kernel will not give fails closed as [ToolError.Io]: without it the descriptor cannot be shown to have
 * stayed inside.
 */
internal fun checkDescriptorInsideRoots(
    fd: Int,
    roots: List<String>,
) {
    val real = openedPath(fd) ?: throw ToolException(ToolError.Io)
    checkInsideRoots(PosixPathProbe, real, roots)
}

/** Runs [block], closing [fd] if it throws, so a refused descriptor never leaks. */
internal inline fun <T> closeOnFailure(
    fd: Int,
    block: () -> T,
): T {
    var done = false
    try {
        val result = block()
        done = true
        return result
    } finally {
        if (!done) closeDescriptor(fd)
    }
}

// A failed close cannot be acted on: the descriptor is released either way, and for the files written here the bytes
// were already handed to the kernel by write.
internal fun closeDescriptor(fd: Int) {
    close(fd)
}

/** Every byte left in [fd], reading until end of file; an interrupted read is retried. */
@OptIn(ExperimentalForeignApi::class)
internal fun readAll(fd: Int): ByteArray {
    var bytes = ByteArray(READ_CHUNK)
    var size = 0
    var done = false
    while (!done) {
        if (size == bytes.size) bytes = bytes.copyOf(size + READ_CHUNK)
        val space = bytes.size - size
        val count = bytes.usePinned { read(fd, it.addressOf(size), space.toULong()) }
        when {
            count > 0 -> size += count.toInt()
            count == 0L -> done = true
            errno != EINTR -> throw ToolException(ToolError.Io)
        }
    }
    return bytes.copyOf(size)
}

/** Writes all of [bytes] to [fd], continuing after a short write and retrying an interrupted one. */
@OptIn(ExperimentalForeignApi::class)
internal fun writeAll(
    fd: Int,
    bytes: ByteArray,
) {
    var written = 0
    while (written < bytes.size) {
        val left = bytes.size - written
        val count = bytes.usePinned { write(fd, it.addressOf(written), left.toULong()) }
        when {
            count >= 0 -> written += count.toInt()
            errno != EINTR -> throw ToolException(ToolError.Io)
        }
    }
}
