package cox.mcp

import kotlin.experimental.ExperimentalNativeApi

@OptIn(ExperimentalNativeApi::class)
internal actual val onWindows: Boolean = Platform.osFamily == OsFamily.WINDOWS
