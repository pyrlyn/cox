package cox.pluginhost

import cox.pluginapi.API_MAJOR
import cox.pluginapi.AbiJson
import cox.pluginapi.Capabilities
import cox.pluginapi.CapabilityLines
import cox.pluginapi.InitIn
import cox.pluginapi.ModelTier
import cox.pluginapi.PluginManifest
import cox.pluginapi.SessionInfo
import cox.pluginapi.Surface
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * The capability lines a plugin holds in a session: the seam the grants (K7g) fill. The host functions only read the
 * lines; which of the manifest's lines the user approved, and how that is stored, is the loader's decision.
 */
public fun interface GrantedLines {
    /** The lines in effect for [manifest]'s plugin. */
    public fun lines(manifest: PluginManifest): Set<String>

    public companion object {
        /**
         * Until the grants land: every line the host functions check, granted as the manifest asks for it, spelled
         * as the archive's `grant::capability_list` spelled it, so the grants' own list replaces it line for line.
         */
        public val MANIFEST: GrantedLines = GrantedLines { manifestLines(it.capabilities) }
    }
}

/** [manifest]'s plugin's host functions with the lines [grants] says are in effect. */
public fun HostEnv.Companion.forManifest(
    manifest: PluginManifest,
    surface: Surface = Surface.Terminal,
    services: HostServices = HostServices(),
    log: PluginLog? = null,
    grants: GrantedLines = GrantedLines.MANIFEST,
): HostEnv = HostEnv(manifest.id, surface, grants.lines(manifest), services, log)

/**
 * `cox_init`'s input (the archive's `init_input_on_surface`): the plugin's `[plugins.<id>]` table ([config], an empty
 * table when there is none) and the capability tables it was granted, without those that cannot work on [surface].
 */
public fun initInput(
    manifest: PluginManifest,
    session: SessionInfo,
    surface: Surface = Surface.Terminal,
    config: JsonElement? = null,
): InitIn {
    val caps = AbiJson.encodeToJsonElement(Capabilities.serializer(), manifest.capabilities) as JsonObject
    val removed =
        buildSet {
            if (surface != Surface.Terminal) add(TERMINAL)
            if (surface != Surface.Desktop) add(DESKTOP)
            if (surface == Surface.Headless || surface == Surface.Acp) add(CapabilityLines.UI)
        }
    val kept =
        JsonObject(
            caps.filterKeys { it !in removed }.mapValues { (name, table) ->
                offSurface(name, table, surface)
            },
        )
    return InitIn(
        api = API_MAJOR,
        pluginId = manifest.id,
        // Both were serde `Value`s in the archive, which keep object keys in byte order.
        config = sortedKeys(config ?: JsonObject(emptyMap())),
        session = session,
        granted = sortedKeys(kept),
        surface = surface,
    )
}

// `ui.keys` is the old spelling of `terminal.keys`, which works only on the terminal.
private fun offSurface(
    name: String,
    table: JsonElement,
    surface: Surface,
): JsonElement {
    if (name != CapabilityLines.UI || surface == Surface.Terminal || table !is JsonObject) return table
    return JsonObject(table - KEYS)
}

private fun manifestLines(caps: Capabilities): Set<String> =
    buildSet {
        val lists =
            listOf(
                CapabilityLines.HOOKS to caps.hooks,
                CapabilityLines.INVOKE to caps.invoke,
                CapabilityLines.NET to caps.net,
                UI_RENDER to caps.ui.render,
            )
        for ((kind, items) in lists) items.forEach { add(CapabilityLines.entry(kind, it)) }
        val flags =
            listOf(
                CapabilityLines.CONTEXT to caps.context,
                CapabilityLines.KV to caps.kv,
                UI_STATUS to caps.ui.status,
                UI_PANEL to caps.ui.panel,
                UI_OVERLAY to caps.ui.overlay,
                UI_COMMANDS to caps.ui.commands,
                CapabilityLines.DESKTOP_NOTIFY to caps.desktop.notify,
                CapabilityLines.DESKTOP_CANVAS to caps.desktop.canvas,
            )
        for ((line, on) in flags) if (on) add(line)
        when (caps.model) {
            ModelTier.Cheap -> add(CapabilityLines.MODEL_CHEAP)
            ModelTier.Code -> add(CapabilityLines.MODEL_CODE)
            null -> Unit
        }
    }

private const val TERMINAL = "terminal"
private const val DESKTOP = "desktop"
private const val KEYS = "keys"
private const val UI_RENDER = "ui.render"
private const val UI_STATUS = "ui.status"
private const val UI_PANEL = "ui.panel"
private const val UI_OVERLAY = "ui.overlay"
private const val UI_COMMANDS = "ui.commands"
