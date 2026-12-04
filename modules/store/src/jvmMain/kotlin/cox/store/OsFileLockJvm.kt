package cox.store

import java.nio.channels.FileChannel
import java.nio.channels.OverlappingFileLockException
import java.nio.file.Paths
import java.nio.file.StandardOpenOption

internal actual fun tryOsLock(path: String): OsFileLock? {
    val channel =
        FileChannel.open(Paths.get(path), StandardOpenOption.CREATE, StandardOpenOption.READ, StandardOpenOption.WRITE)
    val lock =
        try {
            channel.tryLock()
        } catch (_: OverlappingFileLockException) {
            // The JVM tracks its own locks and refuses a second one instead of letting the OS decide: another
            // open in this JVM holds it, which is what another process holding it looks like to a native target.
            null
        }
    if (lock == null) channel.close()
    return lock?.let {
        OsFileLock {
            it.release()
            channel.close()
        }
    }
}

internal actual fun currentPid(): Long = ProcessHandle.current().pid()
