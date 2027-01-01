package cox.session

import cox.core.ExecPath
import cox.core.Lineage
import cox.core.Session
import cox.core.SessionSetup
import cox.core.Stable
import cox.core.notice
import cox.ext.HookChain
import cox.ext.ShellHooks
import cox.mcp.Connections
import cox.mcp.McpClient
import cox.memory.memoryHome
import cox.pluginhost.LivePlugins
import cox.pluginhost.PluginUi
import cox.pluginhost.Redraws
import cox.protocol.Config
import cox.protocol.Event
import cox.protocol.ExternalAgent
import cox.protocol.Hook
import cox.protocol.Level
import cox.protocol.Presence
import cox.protocol.Provider
import cox.protocol.SandboxMode
import cox.protocol.SessionId
import cox.protocol.StoreError
import cox.protocol.StoreException
import cox.protocol.Tool
import cox.provider.Credentials
import cox.provider.sidecar.SidecarHost
import cox.sandbox.Sandbox
import cox.sandbox.backend
import cox.store.Claim
import cox.store.CloudRunStore
import cox.store.SessionLock
import cox.store.SqliteStore
import cox.store.claimSession
import cox.store.cloudRuns
import cox.store.plugins
import cox.telemetry.Telemetry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.io.files.Path

/** Where a session lives on this machine. */
public class Places(
    /** The working directory, canonical, as the model is told and as relative paths are read. */
    public val cwd: String,
    /** The cox home: the store, the checkpoints and the memory live here. */
    public val home: Path,
    /** The user's home, which `~/` in permission rules stands for. */
    public val userHome: String? = null,
    /** The git checkout [cwd] is in: the workspace when the config names no root. */
    public val projectRoot: String? = null,
    /**
     * The main checkout every worktree of the repository shares, so the sessions of one repository see each other
     * whatever tree they edit; `null` falls back to [projectRoot], then [cwd].
     */
    public val project: String? = null,
)

/** Everything [openSession] needs. [config] is the effective config the surface loaded from its own flags. */
public class SessionSpec(
    public val config: Config,
    public val places: Places,
    /** What `ask_user` answers when nobody is there to ask. */
    public val answer: String? = null,
    /** The session to reopen, or the parent a new one starts from; `null` starts a new one from nothing. */
    public val origin: Origin? = null,
    /** Who drives the session (`headless`, `acp`, `app`), named to a second process that tries to open it. */
    public val surface: String = HEADLESS,
    /** What the surface puts in place of the configured parts. */
    public val standIns: StandIns = StandIns(),
) {
    /** The session to reopen, if any. */
    public val resume: SessionId? get() = (origin as? Origin.Resume)?.id

    public companion object {
        public const val HEADLESS: String = "headless"

        /** The terminal UI, the line-by-line `--plain` one included: plugins contribute to it as to a terminal. */
        public const val TUI: String = "tui"
    }
}

/** Where a session comes from when it is not new: its own rollout, or a parent it starts from as a child. */
public sealed interface Origin {
    /** Session [id], reopened as its rollout left it. */
    public data class Resume(
        public val id: SessionId,
    ) : Origin

    /** A new session started from [parent], whose row names that parent. */
    public sealed interface Child : Origin {
        public val parent: SessionId
    }

    /** The parent's history up to the end of main turn [turn], or all of it. */
    public data class Fork(
        override val parent: SessionId,
        public val turn: Int? = null,
    ) : Child

    /** A fresh start that carries the parent's [summary], when there is one, and the [objective]. */
    public data class Handoff(
        override val parent: SessionId,
        public val objective: String,
        public val summary: String? = null,
    ) : Child
}

/** Parts a surface supplies itself instead of the ones the config and the machine would give. */
public class StandIns(
    /** A provider that replaces the configured one: the scripted and replay doubles the command line wires in. */
    public val provider: Provider? = null,
    /** Tools another party backs (the ACP client's), which take the place of the built-in ones of their names. */
    public val tools: List<Tool> = emptyList(),
    /**
     * Someone is at the surface to answer: `ask_user`'s questions are asked and [SessionSpec.answer] is unused, and an
     * MCP server may elicit.
     */
    public val asks: Boolean = false,
    /**
     * The provider sidecar that makes the configured provider's calls in place of its native wire, by Koog in a JVM
     * beside cox; `null` keeps the native wire.
     */
    public val sidecar: SidecarHost? = null,
    /** The ACP client that drives a plugin's `acp` external agents; `null` leaves such entries out with a warning. */
    public val acpAgents: AcpAgents? = null,
)

/** A built session and what it holds open; [close] ends the session and gives everything back. */
public class Opened internal constructor(
    public val session: Session,
    /** [SessionSpec.config] with the defaults [openSession] filled in. */
    public val config: Config,
    /**
     * What was skipped while the session was built, in order: an extension file that did not load, an MCP server
     * that did not start or could not be sandboxed. The session runs without it; the surface decides how to show it.
     */
    public val warnings: List<String>,
    /** The skills, slash commands and agents the session read, for the surface's palette and lists. */
    public val extensions: Extensions,
    private val held: Held,
) {
    private val store = held.store
    private val presence = held.presence

    /**
     * The other live sessions of this session's project, newest heartbeat first; none where the machine keeps no
     * presence records. Reads the disk, so a caller keeps it off a thread that draws.
     */
    public fun siblings(): List<Presence> = presence?.others().orEmpty()

    /** The started plugins' UI calls; `null` where no plugin runs. */
    public val pluginUi: PluginUi? get() = held.plugins?.ui

    /** Where the started plugins' redraws go, for the surface that draws their slots; `null` where none runs. */
    public val pluginRedraws: Redraws? get() = held.plugins?.live?.redraws

    /** The plugins that did not load for want of the user's approval, in discovery order. */
    public val grantAsks: List<GrantAsk> get() =
        held.plugins
            ?.report
            ?.asks
            .orEmpty()

    /** [other]'s rollout, for a sibling's read-only view; empty when the store cannot read it. */
    public suspend fun rolloutOf(other: SessionId): List<Event> =
        try {
            store.rolloutRead(other).events
        } catch (_: StoreException) {
            emptyList()
        }

    /** Ends the session, stops its MCP servers, then releases its lock and the store; safe to call twice. */
    public suspend fun close() {
        withContext(NonCancellable) {
            try {
                session.end()
            } finally {
                presence?.end()
                held.mcp.forEach { it.close() }
                // After the session ended, so the plugins heard its `SessionEnd`, and before the store their kv uses.
                held.plugins?.close()
                // The session's last events have been offered; what the collector does not take in time is given up.
                held.telemetry?.close()
                held.lock.release()
                store.close()
            }
        }
    }
}

/**
 * Opens the store under the cox home, picks the provider, builds the tools this machine can back, connects the MCP
 * servers [mcp] reaches unless `--no-mcp` said otherwise, and starts (or reopens) the session. A session another
 * process drives is refused: one writer per rollout.
 */
public suspend fun openSession(
    spec: SessionSpec,
    machine: Machine,
    credentials: Credentials,
    detached: CoroutineScope,
    mcp: McpHost? = null,
): Opened {
    val shell = machine.shell
    // A host where nothing runs commands has nothing to confine either, so it raises no notice.
    val approval =
        shell?.let {
            effectiveApproval(backend(machine.host, spec.config.sandbox.linuxBackend), spec.config.permissions.approval)
        }
    val settled = settled(spec, approval)
    val places = spec.places
    val store = SqliteStore.open(places.home)
    var lock: SessionLock? = null
    var servers: Connections? = null
    var plugins: SessionPlugins? = null
    var opened = false
    val asker = SessionAsker()
    try {
        spec.resume?.let { lock = claim(store, it, spec.surface) }
        // Connected before the tools are fixed, so `tool_search` indexes the servers' tools too.
        if (mcp != null && settled.mcp.enabled) {
            val person = asker.takeIf { spec.standIns.asks }
            servers = McpServers(settled, places, machine, mcp).connect(store, ask = person)
        }
        val memory = memoryHome(places.home, places.cwd)
        val extensions = readExtensions(places, settled, machine.home.headers, memory)
        val sources = ToolSources(spec.answer, store, memory, detached, spec.standIns.tools, spec.standIns.asks)
        // Picked ahead: a plugin's `cox_init` runs for the session before its tools join it.
        val id = spec.resume ?: SessionId.new()
        plugins =
            machine.home.plugins?.let {
                val wrap = agentWrap(machine, settled)
                PluginAssembly(it, settled, places, store.plugins(), pluginSurface(spec.surface), wrap).load(id)
            }
        // After the plugins started: a section one of them serves can be the session's provider.
        val served = plugins?.let { pluginProviders(settled, it.live, credentials) }
        // A tier left on a section that moved to a plugin opens on the default tier rather than failing.
        val (config, moved) = MovedSections.fallBack(served?.config ?: settled, served?.served?.keys.orEmpty())
        val provider = sessionProvider(spec, config, served, machine, credentials)
        val extra = skillTools(extensions) + servers?.tools.orEmpty() + plugins?.tools.orEmpty()
        val tools = builtinTools(machine, sources, extra)
        val presence = machine.home.presence?.let { presenceWriter(it, places) }
        val agents = sessionAgents(plugins, config, spec, machine, AgentInputs(id, store.cloudRuns(), credentials))
        val hook = sessionHook(config, machine, places.cwd, plugins?.hooks.orEmpty())
        val export = sessionExport(id, config, tools, machine)
        val joined = Joined(id, hook, plugins, served, agents, export)
        val parts = SessionParts(provider, tools, store, approval, machine, presence)
        val session = start(spec, config, parts, extensions.stable, joined)
        val claimed = lock ?: claim(store, session.id, spec.surface)
        firstNotices(session, plugins?.live, approval, runsCommands = shell != null, config)
        plugins?.bind(session, detached)
        asker.bind(session)
        val warnings = extensions.notices + servers?.notices.orEmpty() + joined.warnings + moved
        presence?.begin(session.id)
        export.telemetry?.start()
        val held = Held(store, claimed, servers?.clients.orEmpty(), presence, plugins, export.telemetry)
        return Opened(session, config, warnings, extensions, held).also { opened = true }
    } finally {
        // A failed open gives back what it took, so the store and the session are free for the next attempt.
        if (!opened) {
            withContext(NonCancellable) {
                servers?.clients?.forEach { it.close() }
                plugins?.close()
                lock?.release()
                store.close()
            }
        }
    }
}

// What `cox_init` queued, then what the sandbox means for the commands the session runs.
private suspend fun firstNotices(
    session: Session,
    plugins: LivePlugins?,
    approval: EffectiveApproval?,
    runsCommands: Boolean,
    config: Config,
) {
    plugins?.takeNotices()?.forEach { (level, text) -> session.notice(level, text) }
    approval?.notice?.let { session.notice(Level.SECURITY, it) }
    // The surface keeps this line up while commands run with the sandbox off.
    if (runsCommands && config.sandbox.mode == SandboxMode.DANGER_FULL_ACCESS) {
        session.notice(Level.SECURITY, ExecPath.DANGER_FULL_ACCESS)
    }
}

/** What an open session holds and gives back when it closes. */
internal class Held(
    val store: SqliteStore,
    val lock: SessionLock,
    val mcp: List<McpClient>,
    val presence: PresenceWriter?,
    val plugins: SessionPlugins?,
    val telemetry: Telemetry?,
)

private class SessionParts(
    val provider: Provider,
    val tools: List<Tool>,
    val store: SqliteStore,
    val approval: EffectiveApproval?,
    val machine: Machine,
    val presence: PresenceWriter?,
)

// A stand-in first, then a section a plugin serves, then the configured client.
private fun sessionProvider(
    spec: SessionSpec,
    config: Config,
    served: PluginProviders?,
    machine: Machine,
    credentials: Credentials,
): Provider =
    spec.standIns.provider
        ?: served?.served?.get(config.tiers.code.provider)
        ?: providerFor(config, machine.http, credentials, spec.standIns.sidecar)

private fun presenceWriter(
    parts: PresenceParts,
    places: Places,
): PresenceWriter {
    val project = places.project ?: places.projectRoot ?: places.cwd
    return PresenceWriter(parts, parts.files(places.home), places.cwd, project)
}

private suspend fun start(
    spec: SessionSpec,
    config: Config,
    parts: SessionParts,
    stable: Stable,
    joined: Joined,
): Session {
    val places = spec.places
    val files = parts.machine.files
    val setup =
        SessionSetup(
            config = config,
            provider = parts.provider,
            tools = parts.tools,
            store = parts.presence?.watching(parts.store) ?: parts.store,
            archive = parts.store,
            cwd = places.cwd,
            home = places.userHome,
            confines = parts.approval != null && parts.approval.notice == null,
            checkpointer =
                files?.let {
                    parts.machine.home.checkpoints
                        ?.invoke(places.home.toString(), it)
                },
            stable = stable,
            hook = joined.hook,
            id = joined.id,
            advisors = joined.plugins?.advisors().orEmpty(),
            tap = bothTaps(joined.plugins?.tap, joined.export.telemetry),
            pluginProviders = joined.served?.served.orEmpty(),
            externalAgents = joined.agents.first,
        )
    return when (val origin = spec.origin) {
        is Origin.Resume -> Session.resume(setup, origin.id)
        is Origin.Child -> Session.child(setup, origin.parent, seed(origin, parts.store))
        null -> Session.open(setup)
    }
}

// What the session takes from the parts built before it: its id, its hooks as one chain, and the started plugins
// with the provider sections they serve.
private class Joined(
    val id: SessionId,
    val hook: Hook?,
    val plugins: SessionPlugins?,
    val served: PluginProviders?,
    /** The drivers of the plugins' external and cloud agents, and why any entry was left out. */
    val agents: Pair<List<ExternalAgent>, List<String>>,
    val export: Export,
) {
    /** Why a plugin, a provider row or an external agent a plugin declared was skipped, or the export is off. */
    val warnings: List<String> get() =
        plugins?.report?.warnings.orEmpty() + served?.warnings.orEmpty() + agents.second + export.warnings
}

/** The session's own parts an agent driver records against: its id, the cloud runs table, the key lookup. */
private class AgentInputs(
    val session: SessionId,
    val runs: CloudRunStore,
    val credentials: Credentials,
)

// One driver per granted plugin's external or cloud agent whose program and key are there; none where agents cannot
// start or read the repository.
private fun sessionAgents(
    plugins: SessionPlugins?,
    config: Config,
    spec: SessionSpec,
    machine: Machine,
    inputs: AgentInputs,
): Pair<List<ExternalAgent>, List<String>> {
    val parts = machine.home.plugins?.agents ?: return emptyList<ExternalAgent>() to emptyList()
    val environment =
        machine.shell
            ?.bash
            ?.environment
            .orEmpty()
    val credentials = inputs.credentials
    val host = AgentHost(spec.places, environment, parts, credentials, spec.standIns.acpAgents, machine.parser)
    val (external, externalLeftOut) = externalDrivers(plugins?.agents?.external.orEmpty(), config, host)
    val site = CloudSite(inputs.session, spec.places, inputs.runs, parts.git, machine.http, credentials)
    val (cloud, cloudLeftOut) = cloudDrivers(plugins?.agents?.cloud.orEmpty(), config, site)
    return external + cloud to externalLeftOut + cloudLeftOut
}

/**
 * The session's hooks: the user's `[[hooks.<Event>]]` and Claude Code's `settings.json` hooks first, run as shell
 * commands under the session's own sandbox policy, then each plugin's in id order. `null` when there are none.
 */
private fun sessionHook(
    config: Config,
    machine: Machine,
    cwd: String,
    plugins: List<Pair<String, Hook>>,
): Hook? {
    val shell = machine.shell
    val pipes = shell?.pipes
    val wanted = config.hooks.enabled && config.hooks.events.isNotEmpty()
    val commands =
        if (shell == null || pipes == null || !wanted) {
            null
        } else {
            val sandbox = Sandbox(machine.host, shell.paths)
            val policy = config.sandbox.policy()
            val roots = config.core.workspaceRoots
            ShellHooks(config.hooks, SandboxedHookProcess(sandbox, policy, roots, cwd, shell.bash.environment, pipes))
        }
    return if (commands == null && plugins.isEmpty()) null else HookChain(commands, plugins)
}

// The parent's rollout is only read: the child's own file holds everything it starts from.
private suspend fun seed(
    origin: Origin.Child,
    store: SqliteStore,
): List<Event> =
    when (origin) {
        is Origin.Fork -> {
            val parent = store.rolloutRead(origin.parent).events
            if (parent.isEmpty()) throw StoreException(StoreError.NotFound)
            Lineage.fork(parent, origin.turn)
        }

        is Origin.Handoff -> {
            Lineage.handoff(origin.parent, origin.objective, origin.summary)
        }
    }

// An empty `core.workspace_roots` means the git checkout of the working directory, else the directory itself.
private fun settled(
    spec: SessionSpec,
    approval: EffectiveApproval?,
): Config {
    val config = spec.config
    val roots = config.core.workspaceRoots.ifEmpty { listOf(spec.places.projectRoot ?: spec.places.cwd) }
    return config.copy(
        core = config.core.copy(workspaceRoots = roots),
        permissions = config.permissions.copy(approval = approval?.policy ?: config.permissions.approval),
    )
}

private suspend fun claim(
    store: SqliteStore,
    id: SessionId,
    surface: String,
): SessionLock =
    when (val claim = store.claimSession(id, surface)) {
        is Claim.Held -> claim.lock
        is Claim.Busy -> throw SessionException(SessionError.Busy(id, claim.holder.toString()))
    }
