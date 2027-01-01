package cox.session

import cox.core.Session
import cox.core.notice
import cox.pluginapi.CloudAgentDecl
import cox.pluginapi.PluginManifest
import cox.pluginapi.Surface
import cox.pluginhost.CoreFailure
import cox.pluginhost.Discovered
import cox.pluginhost.DiscoveredPlugin
import cox.pluginhost.EffectiveGrants
import cox.pluginhost.ExternalAgentCommand
import cox.pluginhost.ExternalAgentException
import cox.pluginhost.FsError
import cox.pluginhost.GrantVerdict
import cox.pluginhost.GrantedLines
import cox.pluginhost.HostServices
import cox.pluginhost.LivePlugins
import cox.pluginhost.ModelCaller
import cox.pluginhost.PackageState
import cox.pluginhost.PluginError
import cox.pluginhost.PluginLoader
import cox.pluginhost.PluginSource
import cox.pluginhost.PluginTap
import cox.pluginhost.PluginUi
import cox.pluginhost.ProgramFiles
import cox.pluginhost.StoreKv
import cox.pluginhost.ToolInvoker
import cox.pluginhost.WasiMounts
import cox.pluginhost.advisors
import cox.pluginhost.grantScope
import cox.pluginhost.providerHostInNet
import cox.pluginhost.tap
import cox.pluginhost.ui
import cox.pluginhost.verdictFor
import cox.protocol.Advisor
import cox.protocol.Config
import cox.protocol.CoreError
import cox.protocol.CoreException
import cox.protocol.GrantScope
import cox.protocol.Hook
import cox.protocol.Level
import cox.protocol.PluginStore
import cox.protocol.ProviderEvent
import cox.protocol.Request
import cox.protocol.SessionId
import cox.protocol.Tier
import cox.protocol.Tool
import cox.protocol.ToolException
import cox.protocol.ToolResult
import cox.provider.HttpTransport
import cox.store.SqliteStore
import cox.store.plugins
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import kotlin.time.Duration.Companion.seconds

/**
 * How this machine runs plugins; `null` in [HomeParts] on a host where they do not (Windows until kwa builds there),
 * where no plugin loads. Each part reaches the disk, so a test hands in its own.
 */
public class PluginParts(
    /** Finds the plugins of a cox home and of a project root. */
    public val discover: (coxHome: String, projectRoot: String?) -> Discovered,
    /** The module bytes of a loaded package: [path] inside the package [dir]; throws [PluginError.Load]. */
    public val module: (dir: String, path: String) -> ByteArray,
    /**
     * The WASI mounts the granted `fs` capability of [manifest] maps to, with `$WORKSPACE` at [workspace] and the
     * plugin data under the cox home; throws [FsError].
     */
    public val mounts: (manifest: PluginManifest, coxHome: String, workspace: String) -> WasiMounts,
    public val loader: PluginLoader,
    /** `cox_http`'s way out; it must not follow redirects. `null` refuses every call. */
    public val http: HttpTransport? = null,
    /** How a granted plugin's `[[external_agents]]` are checked and started; `null` offers none. */
    public val agents: AgentParts? = null,
)

/** How external agents are checked on disk and started on this machine, and how cloud agents read the repository. */
public class AgentParts(
    public val files: ProgramFiles,
    public val spawner: AgentSpawner,
    public val git: GitRead,
)

/** What the user is told about a session's plugins. */
internal class PluginReport(
    /** Why any plugin did not load, or loaded without some of its parts, in order. */
    val warnings: List<String>,
    /** The plugins that wait for the user's approval, which a surface may ask about. */
    val asks: List<GrantAsk> = emptyList(),
)

/** The agents granted plugins declare, in plugin id order. */
internal class PluginAgents(
    /** Each `[[external_agents]]` entry, resolved and wrapped. */
    val external: List<ExternalAgentCommand> = emptyList(),
    /** Each `[[cloud_agents]]` entry, as declared: nothing of the plugin runs for one. */
    val cloud: List<CloudAgentDecl> = emptyList(),
)

/**
 * A session's started plugins, what they add to it, and why any of them did not load, in order. It also holds the
 * plugins' way back into the session, bound once the session is built: the event tap, `cox_invoke_tool` and
 * `cox_model_call`.
 */
internal class SessionPlugins(
    val live: LivePlugins,
    val tools: List<Tool>,
    val hooks: List<Pair<String, Hook>>,
    val report: PluginReport,
    private val seams: LateSeams = LateSeams(),
    val agents: PluginAgents = PluginAgents(),
) : AutoCloseable {
    // The tap hands over notices from inside the session's emit, which must not emit again: one coroutine does.
    private val queued = Channel<List<Pair<Level, String>>>(Channel.UNLIMITED)

    // An `Effects.redraw` goes where `cox_redraw` goes: to whichever surface draws the plugin's slots.
    val tap: PluginTap = live.tap(redraw = live.redraws::mark, notices = { queued.trySend(it) })

    /** The plugins' UI calls; built once, after every plugin started. */
    val ui: PluginUi = live.ui()

    /** Each plugin granted a decision point, by id; a call-out goes through the session once it is bound. */
    fun advisors(): Map<String, Advisor> = live.advisors(seams)

    /** Points the plugins at [session], now built, and starts the tap; its notices are emitted from [detached]. */
    fun bind(
        session: Session,
        detached: CoroutineScope,
    ) {
        seams.session = session
        detached.launch {
            for (batch in queued) batch.forEach { (level, text) -> session.notice(level, text) }
        }
        tap.start()
    }

    override fun close() {
        tap.close()
        queued.close()
        live.close()
    }
}

/**
 * `cox_invoke_tool` and `cox_model_call` for plugins that start before their session exists: until [session] is set
 * every call is refused, and after it each one runs on the session's own permission path, budget and ledger.
 */
internal class LateSeams :
    ToolInvoker,
    ModelCaller {
    var session: Session? = null

    override suspend fun invoke(
        pluginId: String,
        name: String,
        input: JsonElement,
    ): ToolResult = through { it.plugins.invokeTool(pluginId, name, input) }

    override suspend fun call(
        pluginId: String,
        tier: Tier,
        request: Request,
    ): List<ProviderEvent> = through { it.plugins.modelCall(pluginId, tier, request) }

    override suspend fun callOwn(
        pluginId: String,
        section: String,
        model: String,
        request: Request,
    ): List<ProviderEvent> = through { it.plugins.callOwn(pluginId, section, model, request) }

    private suspend fun <T> through(call: suspend (Session) -> T): T {
        val session = session ?: throw CoreFailure(CoreError.Denied("the session is not running yet"))
        return try {
            call(session)
        } catch (failure: CoreException) {
            throw CoreFailure(failure.error, failure)
        }
    }
}

/** The plugins of the session [id], started, or `null` on a machine without plugins. */
internal suspend fun loadPlugins(
    spec: SessionSpec,
    machine: Machine,
    settled: Config,
    store: SqliteStore,
    id: SessionId,
): SessionPlugins? =
    machine.home.plugins?.let {
        val wrap = agentWrap(machine, settled)
        PluginAssembly(it, settled, spec.places, store.plugins(), pluginSurface(spec.surface), wrap).load(id)
    }

/**
 * The plugin side of session assembly (the archive's `load_plugins_for_surface` and `plugin_tools`): discovers the
 * plugins, loads only those whose grant check says granted, with their host functions bound to the grant, and runs
 * each one's `cox_init` before the session is built, so its granted tools are in the tool list from the first request
 * and the cache-stable prefix never changes under a running session. Every plugin that does not load is a warning
 * naming the command that would load it; none is fatal.
 */
internal class PluginAssembly(
    private val parts: PluginParts,
    private val config: Config,
    private val places: Places,
    private val store: PluginStore,
    private val surface: Surface,
    /** The session's sandbox wrap for an external agent's program; it throws [ExternalAgentException] to refuse. */
    private val wrap: (program: String, args: List<String>) -> List<String>,
) {
    private val warnings = ArrayList<String>()
    private val asks = ArrayList<GrantAsk>()
    private val external = ArrayList<ExternalAgentCommand>()
    private val cloud = ArrayList<CloudAgentDecl>()
    private val coxHome = places.home.toString()
    private val root = places.projectRoot

    /** Loads and starts the plugins for session [id]. */
    suspend fun load(id: SessionId): SessionPlugins {
        val plugins = config.plugins
        if (!parts.loader.available || !plugins.enabled) {
            return SessionPlugins(LivePlugins(surface), emptyList(), emptyList(), PluginReport(warnings))
        }
        val found = parts.discover(coxHome, root)
        warnings += found.notices
        val effective = EffectiveGrants.granted(found, store, root)
        val seams = LateSeams()
        val services = HostServices(kv = StoreKv(store), tools = seams, models = seams, http = parts.http)
        val live = LivePlugins(surface, grants = GrantedLines { effective.lines(it) }, services = services)
        for (plugin in found.plugins) {
            val manifest = loadable(plugin) ?: continue
            if (load(live, plugin, manifest)) {
                external += externalAgents(plugin, manifest)
                cloud += manifest.cloudAgents
            }
        }
        warnings += live.start(id, places.cwd) { plugins.entries[it] }
        val (tools, dropped) = live.tools()
        warnings += dropped
        val hooks = live.hooks(config.hooks.timeoutS.seconds)
        return SessionPlugins(live, tools, hooks, PluginReport(warnings, asks), seams, PluginAgents(external, cloud))
    }

    // Whether the plugin is in: loaded, or a package with no module to load.
    private fun load(
        live: LivePlugins,
        plugin: DiscoveredPlugin,
        manifest: PluginManifest,
    ): Boolean {
        val path = manifest.wasm ?: return true
        val failure =
            try {
                val wasm = parts.module(plugin.dir, path)
                live.load(parts.loader, manifest, wasm, parts.mounts(manifest, coxHome, places.cwd), plugin.dir)
                null
            } catch (error: PluginError) {
                "${error.message}"
            } catch (error: FsError) {
                "${error.message}"
            } catch (error: ToolException) {
                "${error.message}"
            }
        failure?.let { warnings += "plugin ${plugin.id} failed to load: $it" }
        return failure == null
    }

    // A granted plugin's external agents, each resolved inside its package and wrapped; one that cannot be is a
    // warning, never run bare.
    private fun externalAgents(
        plugin: DiscoveredPlugin,
        manifest: PluginManifest,
    ): List<ExternalAgentCommand> {
        val files = parts.agents?.files ?: return emptyList()
        return manifest.externalAgents.mapNotNull { decl ->
            try {
                ExternalAgentCommand.resolve(plugin.id, plugin.dir, decl, files, wrap)
            } catch (refused: ExternalAgentException) {
                warnings += "plugin ${plugin.id}: external agent ${decl.name} skipped: ${refused.message}"
                null
            }
        }
    }

    // The manifest of a plugin that may load here, or `null` with the reason added to the warnings.
    private suspend fun loadable(plugin: DiscoveredPlugin): PluginManifest? {
        val refusal =
            when (val state = plugin.state) {
                is PackageState.Skipped -> "plugin ${plugin.id} skipped: ${state.reason}"
                is PackageState.Loaded -> refusal(plugin, state)
            }
        if (refusal != null) warnings += refusal
        return (plugin.state as? PackageState.Loaded)?.manifest?.takeIf { refusal == null }
    }

    private suspend fun refusal(
        plugin: DiscoveredPlugin,
        loaded: PackageState.Loaded,
    ): String? {
        val id = plugin.id
        val manifest = loaded.manifest
        val enable = "cox plugin enable $id" + if (plugin.source == PluginSource.PROJECT) " --project" else ""
        if (!manifest.runsOn(surface)) {
            val surfaces = manifest.surfaces.orEmpty().joinToString(", ") { it.wireName }
            return "plugin $id runs on $surfaces; skipped on ${surface.wireName}"
        }
        return when (val verdict = verdictFor(plugin, loaded, store, root)) {
            GrantVerdict.Granted -> {
                // `cox_http` to a provider host would skip the usage ledger and the budget.
                providerHostInNet(manifest, config.providers)?.let {
                    "plugin $id is not loaded: its net grant covers the provider host $it"
                }
            }

            GrantVerdict.Disabled -> {
                "plugin $id is disabled; run `$enable` to load it"
            }

            is GrantVerdict.NeedsApproval -> {
                ask(plugin, manifest, verdict)
                val added = verdict.added.joinToString(", ")
                val asks = if (added.isEmpty()) "its package changed" else "it asks for $added"
                "plugin $id is not loaded: $asks and needs approval; run `$enable`"
            }
        }
    }

    // Only a plugin whose grant has somewhere to go is asked about: a project plugin outside a repository is not.
    private fun ask(
        plugin: DiscoveredPlugin,
        manifest: PluginManifest,
        verdict: GrantVerdict.NeedsApproval,
    ) {
        val scope = grantScope(plugin.source, root) ?: return
        val digest = plugin.grantDigest() ?: return
        asks += GrantAsk(plugin, manifest, scope, digest, verdict.added, verdict.removed)
    }
}

/**
 * A plugin that did not load because the user has not approved it at these bytes (the archive's
 * `plugin_grant_requests`): what the terminal's grant dialog shows, and where a yes is stored.
 */
public class GrantAsk(
    public val plugin: DiscoveredPlugin,
    public val manifest: PluginManifest,
    public val scope: GrantScope,
    /** The key the grant is stored and looked up under: the package digest, or a linked plugin's fixed one. */
    public val digest: String,
    /** What approval would newly allow, sorted. */
    public val added: List<String>,
    /** What the stored grant allows and the manifest no longer asks for, sorted. */
    public val removed: List<String>,
)

/** The plugin surface a session spec's surface name stands for; the app is the desktop. */
internal fun pluginSurface(name: String): Surface =
    when (name) {
        SessionSpec.HEADLESS -> Surface.Headless
        Surface.Acp.wireName -> Surface.Acp
        APP -> Surface.Desktop
        else -> Surface.Terminal
    }

private const val APP = "app"
