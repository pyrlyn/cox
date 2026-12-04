package cox.protocol

/** One built-in slash command: its name without the `/`, how it is called, and one line of help. */
public data class CommandRow(
    public val name: String,
    public val usage: String,
    public val help: String,
)

/**
 * The built-in slash commands, in the order the `/` palette lists them. Shared data rather than terminal UI code, so
 * every surface (the terminal's palette, `/help` and parser, a desktop composer's completion) lists the same ones.
 */
public val COMMANDS: List<CommandRow> =
    listOf(
        CommandRow("model", "/model [cheap|code|think] [model]", "switch a tier's model"),
        CommandRow("think", "/think <prompt>", "one turn on the think tier, price confirmed first"),
        CommandRow("mode", "/mode architect|editor", "switch between planning and editing"),
        CommandRow(
            "effort",
            "/effort [low|medium|high|xhigh]",
            "effort for the rest of the session; bare restores the tier default",
        ),
        CommandRow("compact", "/compact [focus]", "compact the context now"),
        CommandRow("rewind", "/rewind", "go back to an earlier turn: code, conversation or both"),
        CommandRow("undo", "/undo", "undo the last turn's file changes"),
        CommandRow("redo", "/redo", "redo what /undo took back"),
        CommandRow("cost", "/cost", "what this session has spent"),
        CommandRow("context", "/context", "where the next request's tokens go"),
        CommandRow("repomap", "/repomap [refresh]", "show or rebuild the repo map"),
        CommandRow("autocompact", "/autocompact", "the compaction threshold and its config source"),
        CommandRow("permissions", "/permissions [default|plan|auto|bypass]", "show or set the permission mode"),
        CommandRow("sandbox", "/sandbox <read-only|workspace-write|danger-full-access>", "set the sandbox mode"),
        CommandRow("resume", "/resume", "pick an earlier session to resume"),
        CommandRow("sessions", "/sessions", "this project's recent sessions"),
        CommandRow("rename", "/rename <title>", "name this session"),
        CommandRow("expand", "/expand <id>", "show an archived tool output in full"),
        CommandRow("agents", "/agents", "live cox sessions in this workspace"),
        CommandRow(
            "loop",
            "/loop <interval> <prompt> [--budget usd] | /loop stop",
            "repeat a prompt on a timer with its own budget cap",
        ),
        CommandRow(
            "refine",
            "/refine <text|list|undo> [--global]",
            "review, apply or undo a change to notes, memory, skills",
        ),
        CommandRow("skills", "/skills", "list skills"),
        CommandRow("hooks", "/hooks", "list hooks"),
        CommandRow("mcp", "/mcp", "MCP servers and their tools"),
        CommandRow("plugin", "/plugin <new|update|remove|list|reload> ...", "manage plugins (PL§13)"),
        CommandRow("doctor", "/doctor", "check the install"),
        CommandRow("clear", "/clear", "new session, same directory"),
        CommandRow("fork", "/fork [turn]", "new child session with the history up to a turn (default: all)"),
        CommandRow(
            "handoff",
            "/handoff <objective>",
            "new child session seeded with a cheap summary and the objective",
        ),
        CommandRow("init", "/init [--force]", "scaffold AGENTS.md for this repo"),
        CommandRow("todo", "/todo", "toggle the todo panel"),
        CommandRow("tasks", "/tasks", "list running background tasks"),
        CommandRow("vim", "/vim", "toggle vim keys"),
        CommandRow("theme", "/theme [name]", "pick a colour theme, previewed live"),
        CommandRow("help", "/help", "this list"),
        CommandRow("quit", "/quit", "exit"),
    )
