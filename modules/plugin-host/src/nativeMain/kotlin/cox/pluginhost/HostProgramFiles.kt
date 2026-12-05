package cox.pluginhost

import fs.EntryKind
import fs.FsException
import fs.entryKind
import fs.isDir
import fs.mode
import kotlinx.io.files.Path

/** [ProgramFiles] on this machine's disk. */
public object HostProgramFiles : ProgramFiles {
    private const val ANY_EXECUTE = 0b001_001_001

    override fun entry(path: String): ProgramEntry? =
        when (read { entryKind(Path(path)) }) {
            null -> null
            EntryKind.File -> ProgramEntry.FILE
            EntryKind.Dir -> ProgramEntry.DIR
            EntryKind.Symlink -> ProgramEntry.LINK
            EntryKind.Other -> ProgramEntry.OTHER
        }

    override fun isExecutable(path: String): Boolean {
        val bits = read { mode(Path(path)) } ?: return false
        return read { isDir(Path(path)) } == false && bits and ANY_EXECUTE != 0
    }

    // An unreadable path is as good as a missing one: neither runs.
    private fun <T> read(probe: () -> T): T? =
        try {
            probe()
        } catch (_: FsException) {
            null
        }
}
