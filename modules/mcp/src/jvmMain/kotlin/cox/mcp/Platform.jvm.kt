package cox.mcp

internal actual val onWindows: Boolean = System.getProperty("os.name").orEmpty().startsWith("Windows")
