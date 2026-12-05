package cox.session

import cox.pluginapi.PluginManifest
import cox.pluginapi.Surface
import cox.pluginhost.Discovered
import cox.pluginhost.DiscoveredPlugin
import cox.pluginhost.EffectiveGrants
import cox.pluginhost.FsError
import cox.pluginhost.GrantVerdict
import cox.pluginhost.GrantedLines
import cox.pluginhost.HostServices
import cox.pluginhost.LivePlugins
import cox.pluginhost.PackageState
import cox.pluginhost.PluginError
import cox.pluginhost.PluginLoader
import cox.pluginhost.PluginSource
import cox.pluginhost.StoreKv
import cox.pluginhost.WasiMounts
import cox.pluginhost.providerHostInNet
import cox.pluginhost.verdictFor
import cox.protocol.Config
import cox.protocol.Hook
import cox.protocol.PluginStore
import cox.protocol.SessionId
import cox.protocol.Tool
import cox.protocol.ToolException
import cox.provider.HttpTransport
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
)

/** A session's started plugins, what they add to it, and why any of them did not load, in order. */
internal class SessionPlugins(
    val live: LivePlugins,
    val tools: List<Tool>,
    val hooks: List<Pair<String, Hook>>,
    val warnings: List<String>,
)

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
) {
    private val warnings = ArrayList<String>()
    private val coxHome = places.home.toString()
    private val root = places.projectRoot

    /** Loads and starts the plugins for session [id]. */
    suspend fun load(id: SessionId): SessionPlugins {
        if (!parts.loader.available) return SessionPlugins(LivePlugins(surface), emptyList(), emptyList(), warnings)
        val found = parts.discover(coxHome, root)
        warnings += found.notices
        val effective = EffectiveGrants.granted(found, store, root)
        val services = HostServices(kv = StoreKv(store), http = parts.http)
        val live = LivePlugins(surface, grants = GrantedLines { effective.lines(it) }, services = services)
        for (plugin in found.plugins) {
            loadable(plugin)?.let { load(live, plugin, it) }
        }
        warnings += live.start(id, places.cwd)
        val (tools, dropped) = live.tools()
        warnings += dropped
        return SessionPlugins(live, tools, live.hooks(config.hooks.timeoutS.seconds), warnings)
    }

    private fun load(
        live: LivePlugins,
        plugin: DiscoveredPlugin,
        manifest: PluginManifest,
    ) {
        val path = manifest.wasm ?: return
        try {
            val wasm = parts.module(plugin.dir, path)
            live.load(parts.loader, manifest, wasm, parts.mounts(manifest, coxHome, places.cwd), plugin.dir)
        } catch (error: PluginError) {
            warnings += "plugin ${plugin.id} failed to load: ${error.message}"
        } catch (error: FsError) {
            warnings += "plugin ${plugin.id} failed to load: ${error.message}"
        } catch (error: ToolException) {
            warnings += "plugin ${plugin.id} failed to load: ${error.message}"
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
                val added = verdict.added.joinToString(", ")
                val asks = if (added.isEmpty()) "its package changed" else "it asks for $added"
                "plugin $id is not loaded: $asks and needs approval; run `$enable`"
            }
        }
    }
}

/** The plugin surface a session spec's surface name stands for; the app is the desktop. */
internal fun pluginSurface(name: String): Surface =
    when (name) {
        SessionSpec.HEADLESS -> Surface.Headless
        Surface.Acp.wireName -> Surface.Acp
        APP -> Surface.Desktop
        else -> Surface.Terminal
    }

private const val APP = "app"
