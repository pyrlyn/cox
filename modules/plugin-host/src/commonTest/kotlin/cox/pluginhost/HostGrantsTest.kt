package cox.pluginhost

import cox.pluginapi.Capabilities
import cox.pluginapi.DesktopCaps
import cox.pluginapi.ModelTier
import cox.pluginapi.PluginManifest
import cox.pluginapi.SessionInfo
import cox.pluginapi.Surface
import cox.pluginapi.TerminalCaps
import cox.pluginapi.UiCaps
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** `cox_init`'s input, the grant seam's default, and the imports every environment serves. */
class HostGrantsTest {
    private val manifest =
        PluginManifest(
            api = 1u,
            id = "jev",
            version = "0.1.0",
            name = "Jev",
            wasm = "plugin.wasm",
            capabilities =
                Capabilities(
                    kv = true,
                    hooks = listOf("PreToolUse"),
                    invoke = listOf("bash"),
                    net = listOf("*.github.com"),
                    model = ModelTier.Code,
                    ui = UiCaps(status = true, keys = true, render = listOf("tool:read")),
                    terminal = TerminalCaps(keys = true),
                    desktop = DesktopCaps(notify = true),
                ),
        )
    private val session = SessionInfo("s1", "/w")

    @Test
    fun initCarriesThePluginsOwnTableAndOnlyTheCapabilitiesItsSurfaceCanUse() {
        val config = Json.parseToJsonElement("""{"route":"cheap","a":{"z":1,"b":2}}""")

        val init = initInput(manifest, session, config = config)
        val headless = initInput(manifest, session, Surface.Headless).granted.jsonObject
        val desktop = initInput(manifest, session, Surface.Desktop).granted.jsonObject

        assertEquals("""{"a":{"b":2,"z":1},"route":"cheap"}""", init.config.toString())
        val granted = init.granted.jsonObject
        assertEquals(JsonPrimitive(true), granted["kv"])
        assertEquals(Surface.Terminal, init.surface)
        assertFalse("desktop" in granted)
        assertTrue("keys" in granted.getValue("ui").jsonObject)
        assertEquals(granted.keys.sorted(), granted.keys.toList())
        assertFalse("desktop" in headless || "terminal" in headless || "ui" in headless, "$headless")
        assertFalse("keys" in desktop.getValue("ui").jsonObject || "terminal" in desktop)
        assertTrue("desktop" in desktop)
        assertEquals(JsonObject(emptyMap()), initInput(manifest, session).config)
    }

    @Test
    fun untilTheGrantsLandAPluginHoldsTheLinesItsManifestAsksFor() {
        assertEquals(
            setOf(
                "hooks:PreToolUse",
                "invoke:bash",
                "net:*.github.com",
                "ui.render:tool:read",
                "kv",
                "ui.status",
                "desktop.notify",
                "model:code",
            ),
            GrantedLines.MANIFEST.lines(manifest),
        )
        val chosen = HostEnv.forManifest(manifest, grants = { setOf("context") })
        assertEquals(Replies.notGranted("kv"), chosen.reply("cox_kv_get", "cox_command", "\"k\""))
        assertEquals("jev", chosen.pluginId)
    }

    @Test
    fun everyAbiImportIsServedByTheEnvironment() {
        val functions = HostEnv("t").functions()
        val stubs = HostFunctions.stubs()

        for (import in HostFunctions.IMPORTS) {
            val call = HostCall("t", "cox_command")
            val served = functions[import]?.invoke(call, "null".encodeToByteArray())?.decodeToString()
            val stub = stubs[import]?.invoke(call, "null".encodeToByteArray())?.decodeToString()
            // Only `cox_redraw` without a redraw sink answers as the archive's unserved import did.
            assertEquals(import.name == "cox_redraw", served == stub, "${import.name}: $served")
        }
    }
}
