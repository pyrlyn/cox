package cox.sandbox

import cox.glob.Utf8Order
import cox.protocol.ToolError
import cox.protocol.ToolException
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.pointed
import kotlinx.cinterop.toKString
import platform.posix.DIR
import platform.posix.DT_DIR
import platform.posix.DT_LNK
import platform.posix.DT_REG
import platform.posix.DT_UNKNOWN
import platform.posix.S_IFDIR
import platform.posix.S_IFLNK
import platform.posix.S_IFMT
import platform.posix.S_IFREG
import platform.posix.closedir
import platform.posix.dirent
import platform.posix.errno
import platform.posix.fdopendir
import platform.posix.readdir
import platform.posix.set_posix_errno

/** What the `S_IFMT` bits of a mode say the entry is. */
internal fun kindOfMode(mode: Int): EntryKind =
    when (mode and S_IFMT) {
        S_IFREG -> EntryKind.FILE
        S_IFDIR -> EntryKind.DIRECTORY
        S_IFLNK -> EntryKind.SYMLINK
        else -> EntryKind.OTHER
    }

/**
 * The entries of the directory open as [fd], which this takes over and closes, sorted by [Utf8Order]. The kind comes
 * from `d_type`; where the filesystem leaves it `DT_UNKNOWN`, from `fstatat` without following, relative to [fd]. An
 * entry that vanishes before it can be classified is [EntryKind.OTHER] rather than a failed listing.
 */
@OptIn(ExperimentalForeignApi::class)
internal fun readEntries(fd: Int): List<DirEntry> {
    val stream = fdopendir(fd)
    if (stream == null) {
        closeDescriptor(fd)
        throw ToolException(ToolError.Io)
    }
    try {
        val entries = mutableListOf<DirEntry>()
        var entry = next(stream)
        while (entry != null) {
            val name = entry.pointed.d_name.toKString()
            val type = entry.pointed.d_type.toInt()
            if (name != CURRENT && name != PARENT) entries += DirEntry(name, kindOf(fd, name, type))
            entry = next(stream)
        }
        // readdir answers null both at the end and on an error; only an error sets errno.
        if (errno != 0) throw ToolException(ToolError.Io)
        return entries.sortedWith(compareBy(Utf8Order) { it.name })
    } finally {
        closedir(stream)
    }
}

@OptIn(ExperimentalForeignApi::class)
private fun next(stream: CPointer<DIR>): CPointer<dirent>? {
    set_posix_errno(0)
    return readdir(stream)
}

private fun kindOf(
    dir: Int,
    name: String,
    type: Int,
): EntryKind =
    when (type) {
        DT_REG -> EntryKind.FILE
        DT_DIR -> EntryKind.DIRECTORY
        DT_LNK -> EntryKind.SYMLINK
        DT_UNKNOWN -> statAt(dir, name)?.kind ?: EntryKind.OTHER
        else -> EntryKind.OTHER
    }
