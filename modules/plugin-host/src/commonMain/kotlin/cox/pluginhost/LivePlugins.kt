package cox.pluginhost

import cox.glob.Utf8Order
import cox.pluginapi.CapabilityLines
import cox.pluginapi.DesktopOut
import cox.pluginapi.InitOut
import cox.pluginapi.NoticeLevel
import cox.pluginapi.PluginManifest
import cox.pluginapi.SessionInfo
import cox.pluginapi.Slot
import cox.pluginapi.Surface
import cox.protocol.Event
import cox.protocol.Hook
import cox.protocol.Level
import cox.protocol.SessionId
import cox.protocol.Tool
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.serialization.json.JsonElement
import kotlin.time.Duration

/**
 * One granted plugin of a session: its single instance, the environment its host functions act on, its grant lines
 * and, once `cox_init` ran, what it declared, with what is unavailable on the surface already dropped.
 */
public class LivePlugin internal constructor(
    public val manifest: PluginManifest,
    public val host: PluginHost,
    public val env: HostEnv,
    public val granted: Set<String>,
    /** The package directory, where a widget image is read from; `null` when the loader did not say. */
    public val dir: String?,
) {
    public val id: String get() = manifest.id

    /** What `cox_init` returned; `null` before [LivePlugins.start]. */
    public var init: InitOut? = null
        internal set

    /** Queued `cox_notify` and `Effects` notices, attributed to the plugin. */
    internal fun takeNotices(): List<Pair<Level, String>> =
        env.takeNotices().map { (level, text) -> level to "plugin $id: $text" }
}

/**
 * Every live plugin of one session and the context they share (the archive's `LivePlugins`): each granted plugin
 * loaded once under its grant, initialised once, and shared by its hooks and tools. This is the one place that builds
 * the per-plugin bundle, so every surface wires the same thing.
 */
public class LivePlugins(
    public val surface: Surface = Surface.Terminal,
    /** The session's folded context, which every plugin's `cox_context` reads. */
    public val context: SessionContext = SessionContext(),
    /** Which capability lines each plugin's host functions are bound to. */
    private val grants: GrantedLines = GrantedLines.MANIFEST,
    /** What every plugin's host functions reach; its context is replaced by [context]. */
    services: HostServices = HostServices(),
) : AutoCloseable {
    private val loaded = ArrayList<LivePlugin>()
    private val shared =
        HostServices(services.kv, context, services.tools, services.models, services.http, services.redraw)

    // Where a plugin tool's call runs until its guest is done, even after its caller stopped waiting.
    private val calls = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** The plugins loaded so far; after [start], only those that started. */
    public val plugins: List<LivePlugin> get() = loaded

    /** Where each plugin's redraws go; the terminal binds it once it draws plugin UI. */
    public val redraws: Redraws = Redraws()

    /**
     * Loads [wasm] of [manifest] with [loader], its host functions bound to its grant lines and the shared services,
     * under [mounts]. Throws [PluginError], as [PluginLoader.load] does.
     */
    public fun load(
        loader: PluginLoader,
        manifest: PluginManifest,
        wasm: ByteArray,
        mounts: WasiMounts,
        dir: String? = null,
    ) {
        val env = HostEnv.forManifest(manifest, surface, servicesOf(manifest.id), grants = grants)
        val host = loader.load(manifest, wasm, env.functions(), mounts = mounts)
        loaded += LivePlugin(manifest, host, env, grants.lines(manifest), dir)
    }

    /**
     * Folds the session's `SessionStarted` (it is emitted while the session is built, before anything could tap it)
     * and runs each plugin's `cox_init` once with its `[plugins.<id>]` table from [config]. A plugin whose init fails
     * is closed and dropped with a warning, never fatal.
     */
    public suspend fun start(
        session: SessionId,
        cwd: String,
        config: (id: String) -> JsonElement? = { null },
    ): List<String> {
        context.fold(Event.SessionStarted(session, "", cwd))
        val info = SessionInfo(session.value, cwd)
        val warnings = ArrayList<String>()
        val failed = ArrayList<LivePlugin>()
        for (plugin in loaded.filter { it.init == null }) {
            try {
                val out = plugin.host.init(initInput(plugin.manifest, info, surface, config(plugin.id)))
                plugin.init = onSurface(plugin, out)
            } catch (error: PluginError) {
                warnings += "plugin ${plugin.id} failed to start: ${error.message}"
                failed += plugin
            }
        }
        failed.forEach { it.host.close() }
        loaded.removeAll(failed.toSet())
        return warnings
    }

    /** Each started plugin as a hook source of the session's chain, by id; [timeout] is `hooks.timeout_s`. */
    public fun hooks(timeout: Duration): List<Pair<String, Hook>> =
        started.map { it.id to PluginHooks(it.id, it.host, it.granted, timeout) }

    /**
     * Each started plugin's granted tools, built from the `cox_init` that already ran and sorted by plugin id, then
     * tool, and a warning for each declared tool that was dropped.
     */
    public fun tools(): Pair<List<Tool>, List<String>> {
        val tools = ArrayList<Tool>()
        val warnings = ArrayList<String>()
        for (plugin in started.sortedWith(compareBy(Utf8Order) { it.id })) {
            val specs = plugin.init?.tools.orEmpty()
            val (mine, dropped) = WasmTool.declared(plugin, specs, calls)
            tools += mine
            warnings += dropped
        }
        return tools to warnings
    }

    /** The notices queued since the last take, in plugin order. */
    public fun takeNotices(): List<Pair<Level, String>> = loaded.flatMap { it.takeNotices() }

    /** Stops every plugin's worker; a call still running answers its caller within its gas. */
    override fun close() {
        loaded.forEach { it.host.close() }
        calls.cancel()
    }

    /** The plugins whose `cox_init` ran. */
    internal val started: List<LivePlugin> get() = loaded.filter { it.init != null }

    // Only the terminal draws plugin slots so far, so only there does `cox_redraw` have somewhere to go; the shared
    // sink carries no id, so each plugin gets one that names it.
    private fun servicesOf(id: String): HostServices {
        if (shared.redraw != null || surface != Surface.Terminal) return shared
        return HostServices(shared.kv, context, shared.tools, shared.models, shared.http) { redraws.mark(id) }
    }

    // What cannot work on this surface is dropped with one notice naming it; on the desktop, what is not granted.
    private fun onSurface(
        plugin: LivePlugin,
        declared: InitOut,
    ): InitOut {
        val dropped = ArrayList<String>()
        var out = declared
        if (surface != Surface.Terminal && out.keys.isNotEmpty()) {
            out = out.copy(keys = emptyList())
            dropped += "keys"
        }
        val noUi = surface == Surface.Headless || surface == Surface.Acp
        if (noUi && listOf(out.commands, out.status, out.panels, out.renderers).any { it.isNotEmpty() }) {
            out = out.copy(commands = emptyList(), status = emptyList(), panels = emptyList(), renderers = emptyList())
            dropped += "ui"
        }
        out = if (surface == Surface.Desktop) grantedOnDesktop(plugin, out) else offDesktop(out, dropped)
        if (dropped.isNotEmpty()) {
            plugin.env.notify(
                NoticeLevel.Info,
                "dropped contributions unavailable on ${surface.wireName}: ${dropped.joinToString(", ")}",
            )
        }
        return out
    }

    private fun offDesktop(
        declared: InitOut,
        dropped: MutableList<String>,
    ): InitOut {
        val desktop = declared.desktop
        if (desktop.inspector != null) dropped += "desktop.inspector"
        if (desktop.toolbar.isNotEmpty()) dropped += "desktop.toolbar"
        if (desktop.palette.isNotEmpty()) dropped += "desktop.palette"
        if (desktop.canvas != null) dropped += "desktop.canvas"
        val status = declared.status.filter { it != Slot.DesktopInspector }
        val panels = declared.panels.filter { it != Slot.DesktopInspector }
        val slotsBefore = declared.status.size + declared.panels.size
        if (status.size + panels.size != slotsBefore) dropped += "desktop.inspector slot"
        return declared.copy(status = status, panels = panels, desktop = DesktopOut())
    }

    private fun grantedOnDesktop(
        plugin: LivePlugin,
        declared: InitOut,
    ): InitOut {
        fun has(line: String) = line in plugin.granted
        val desktop = declared.desktop
        val inspector = desktop.inspector.takeIf { has(DESKTOP_INSPECTOR) }
        val noInspector = { slots: List<Slot> ->
            if (inspector == null) slots.filter { it != Slot.DesktopInspector } else slots
        }
        return declared.copy(
            status = noInspector(declared.status),
            panels = noInspector(declared.panels),
            desktop =
                desktop.copy(
                    inspector = inspector,
                    toolbar = desktop.toolbar.takeIf { has(DESKTOP_TOOLBAR) }.orEmpty(),
                    palette = desktop.palette.takeIf { has(DESKTOP_PALETTE) }.orEmpty(),
                    canvas = desktop.canvas.takeIf { has(CapabilityLines.DESKTOP_CANVAS) },
                ),
        )
    }

    private companion object {
        const val DESKTOP_INSPECTOR = "desktop.inspector"
        const val DESKTOP_TOOLBAR = "desktop.toolbar"
        const val DESKTOP_PALETTE = "desktop.palette"
    }
}
