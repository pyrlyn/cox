package cox.protocol

/**
 * What a child process cox starts (`bash`, hooks, stdio MCP servers) inherits from cox's own environment. Everything
 * else stays behind, API keys above all: a command the model wrote must not be able to read them.
 */
public val CHILD_ENV_ALLOWLIST: List<String> =
    listOf("PATH", "HOME", "LANG", "LC_ALL", "LC_CTYPE", "TERM", "TMPDIR", "USER", "SHELL")
