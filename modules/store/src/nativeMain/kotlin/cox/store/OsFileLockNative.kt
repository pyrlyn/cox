package cox.store

import fs.FileLock
import platform.posix.getpid

internal actual fun tryOsLock(path: String): OsFileLock? =
    FileLock.tryExclusive(path)?.let { lock -> OsFileLock(lock::close) }

internal actual fun currentPid(): Long = getpid().toLong()
