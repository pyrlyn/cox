package cox.session

import platform.posix.getpid

internal actual fun processId(): Long = getpid().toLong()
