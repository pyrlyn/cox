package cox.session

import cox.core.Outcome
import cox.core.Permission
import cox.mcp.CxTemplate
import cox.mcp.Gate
import cox.memory.memoryHome
import cox.protocol.ApprovalPolicy
import cox.protocol.Config
import cox.protocol.SessionId
import cox.protocol.Tool
import cox.protocol.Workspace
import cox.store.SqliteStore
import kotlinx.coroutines.CoroutineScope

// What `cox mcp` serves: cox's own tools, each call through the permission engine. Here and not in the command line
// because the tool set and the engine are the session's, and a second surface that serves tools gets the same ones.

/** The tools `cox mcp` serves by default: reading only. */
public val READ_ONLY_SERVED: List<String> = listOf("read", "grep", "glob")

/** What `--allow-write` adds; `bash` is served only by name. */
public val WRITE_SERVED: List<String> = listOf("edit", "write", "apply_patch")

/**
 * The built-in tools named in [names] that this machine can back, in the session's order. No `tool_search`: a
 * client lists every served tool itself. A name with no tool is left out, as the archive's filter left it.
 */
public fun servedTools(
    machine: Machine,
    store: SqliteStore,
    places: Places,
    detached: CoroutineScope,
    names: List<String>,
): List<Tool> {
    val sources = ToolSources(null, store, memoryHome(places.home, places.cwd), detached)
    return builtinTools(machine, sources).filter { it.spec.name in names }
}

/**
 * The permission engine with the `never` policy: nobody is behind an MCP client to answer an ask, so an ask is
 * refused with its reason. A permission rule that does not parse throws, before anything is served.
 */
public fun neverGate(
    config: Config,
    places: Places,
): Gate {
    val engine = Permission.compile(config.permissions, places.userHome, places.cwd)
    val mode = config.permissions.mode
    val sandbox = config.sandbox.mode
    return Gate { call ->
        when (val outcome = engine.decide(call, mode, ApprovalPolicy.NEVER, sandbox, emptyList())) {
            is Outcome.Allow -> null
            is Outcome.Deny -> outcome.reason
            is Outcome.Ask -> Permission.whyText(outcome.why)
        }
    }
}

/**
 * Where served calls run: the configured workspace roots, else [Places.cwd] alone (the archive's choice, not the git
 * checkout a session would take), under the configured sandbox. [store] archives large output under a session of
 * its own.
 */
public fun servedCx(
    config: Config,
    places: Places,
    store: SqliteStore,
): CxTemplate {
    val roots = config.core.workspaceRoots.ifEmpty { listOf(places.cwd) }
    return CxTemplate(Workspace(places.cwd, roots, roots, config.sandbox.policy()), store, SessionId.new())
}
