package cox.session

import platform.windows.GetCurrentProcessId

internal actual fun processId(): Long = GetCurrentProcessId().toLong()
