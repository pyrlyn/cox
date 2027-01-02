package cox.session

import cox.memory.MemoryGetTool
import cox.memory.MemoryHome
import cox.memory.MemorySaveTool
import cox.memory.MemorySearchTool
import cox.protocol.RepoMapper
import cox.protocol.Tool
import cox.sandbox.Sandbox
import cox.store.SqliteStore
import cox.syntax.Outlines
import cox.tools.Answers
import cox.tools.ApplyPatchTool
import cox.tools.AskUserTool
import cox.tools.BashTool
import cox.tools.EditTool
import cox.tools.ExpandTool
import cox.tools.GlobTool
import cox.tools.GrepTool
import cox.tools.ReadTool
import cox.tools.RepoMapBuilder
import cox.tools.TodoTool
import cox.tools.ToolSearchTool
import cox.tools.WriteTool
import cox.tools.shell.ShellClassifier
import cox.tools.web.WebFetchTool
import kotlinx.coroutines.CoroutineScope

/** What the built-in tools are made from, beside the [Machine]. */
public class ToolSources(
    /** What `ask_user` answers when nobody is there to ask; `null` makes every question fail. */
    public val answer: String?,
    /** The store the memory tools search and write. */
    public val store: SqliteStore,
    /** The project memory the memory tools keep. */
    public val memory: MemoryHome,
    /** Where a detached `bash` keeps running after its call returns; the session's end cancels it. */
    public val detached: CoroutineScope,
    /** Tools that replace the built-in ones of the same names, or join them when this machine has none by that name. */
    public val served: List<Tool> = emptyList(),
    /** Someone is there to answer: `ask_user` asks the surface, and [answer] is not used. */
    public val asks: Boolean = false,
)

/**
 * Every built-in tool this machine can back, then `tool_search` over them, so the deferred ones can be found. A
 * tool whose part the machine lacks is left out: on a host without confined files there is no `read`, and the model
 * is never offered a tool that can only fail. [extra] (the MCP servers' tools) joins before the index is built. A
 * served tool takes the place of the built-in one of its name, so the model sees one `read` whichever hand does the
 * reading.
 */
public fun builtinTools(
    machine: Machine,
    sources: ToolSources,
    extra: List<Tool> = emptyList(),
): List<Tool> {
    val files = machine.files
    val shell = machine.shell
    val tools = mutableListOf<Tool>()
    if (files != null) {
        tools +=
            listOf(
                ReadTool(files, Outlines(machine.parser)),
                EditTool(files),
                WriteTool(files),
                ApplyPatchTool(files),
            )
    }
    if (shell != null) {
        val sandbox = Sandbox(machine.host, shell.paths)
        tools += BashTool(ShellClassifier(machine.parser), sandbox, shell.runner, shell.bash, sources.detached)
    }
    if (files != null) {
        tools += listOf(GrepTool(files), GlobTool(files))
    }
    tools +=
        listOf(
            TodoTool(),
            ExpandTool(),
            AskUserTool(if (sources.asks) Answers.Surface else Answers.Fixed(sources.answer)),
        )
    if (files != null) {
        tools +=
            listOf(
                MemorySaveTool(sources.store, sources.memory, files),
                MemorySearchTool(sources.store, sources.memory, files),
                MemoryGetTool(sources.memory),
            )
    }
    machine.web?.let { tools += WebFetchTool(it) }
    tools += extra
    val served = sources.served.associateBy { it.spec.name }
    val local = tools.map { it.spec.name }.toSet()
    val chosen = tools.map { served[it.spec.name] ?: it } + sources.served.filter { it.spec.name !in local }
    return chosen + ToolSearchTool(chosen.map { it.spec })
}

/** What draws the repo map over this machine's files; `null` where there is no confined access to them. */
internal fun repoMapper(machine: Machine): RepoMapper? =
    machine.files?.let { files ->
        RepoMapBuilder(files, Outlines(machine.parser), machine.git?.let { git -> git::git })
    }
