package cox.sandbox

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UnsafeNumber
import kotlinx.cinterop.convert
import platform.posix.O_CREAT
import platform.posix.O_RDONLY
import platform.posix.O_TRUNC
import platform.posix.O_WRONLY
import platform.posix.mkdir
import platform.posix.open
import platform.posix.rename
import platform.posix.rmdir
import platform.posix.symlink
import platform.posix.unlink

// Plain, unguarded file operations for setting up a tree and for showing what an open without the guard reaches.

private const val FILE_MODE = 0x1A4 // 0o644
private const val DIR_MODE = 0x1ED // 0o755

@OptIn(ExperimentalForeignApi::class, UnsafeNumber::class)
fun makeDir(path: String) {
    check(mkdir(path, DIR_MODE.convert()) == 0) { "mkdir $path" }
}

fun writeText(
    path: String,
    text: String,
) {
    val fd = open(path, O_WRONLY or O_CREAT or O_TRUNC, FILE_MODE)
    check(fd >= 0) { "open $path" }
    try {
        writeAll(fd, text.encodeToByteArray())
    } finally {
        closeDescriptor(fd)
    }
}

/** A plain `open` and `read`, following every symlink: what a tool reading a confined path without the guard gets. */
fun plainRead(path: String): String {
    val fd = open(path, O_RDONLY)
    check(fd >= 0) { "open $path" }
    try {
        return readAll(fd).decodeToString()
    } finally {
        closeDescriptor(fd)
    }
}

fun makeLink(
    target: String,
    link: String,
) {
    check(symlink(target, link) == 0) { "symlink $link" }
}

fun move(
    from: String,
    to: String,
) {
    check(rename(from, to) == 0) { "rename $from" }
}

fun removeFile(path: String) {
    check(unlink(path) == 0) { "unlink $path" }
}

fun removeDir(path: String) {
    check(rmdir(path) == 0) { "rmdir $path" }
}
