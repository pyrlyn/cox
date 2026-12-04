package cox.mcp

internal const val WINDOWS = "windows"
internal const val MACOS = "macos"
internal const val LINUX = "linux"

/**
 * The platform opener for [os] with the URL as its one last argument and no shell in between: the URL comes from an
 * MCP server, and `cmd /C start` would read `& | ^ < > " %` in it as commands. `null` unless the URL is `http(s)`,
 * since a protocol handler also runs `file:` paths, and a leading `-` would reach `open` or `xdg-open` as an option.
 */
internal fun openerArgv(
    os: String,
    url: String,
): List<String>? {
    val lower = url.lowercase()
    if (!lower.startsWith("https://") && !lower.startsWith("http://")) return null
    return when (os) {
        MACOS -> listOf("open", url)
        WINDOWS -> listOf("rundll32", "url.dll,FileProtocolHandler", url)
        else -> listOf("xdg-open", url)
    }
}
