package cox.pluginhost

import cox.pluginapi.AbiJson
import cox.pluginapi.Capabilities
import cox.pluginapi.CommandDecl
import cox.pluginapi.CommandIn
import cox.pluginapi.CommandOut
import cox.pluginapi.InitOut
import cox.pluginapi.KeyDecl
import cox.pluginapi.NoticeLevel
import cox.pluginapi.PluginManifest
import cox.pluginapi.RenderIn
import cox.pluginapi.RenderItemIn
import cox.pluginapi.Slot
import cox.pluginapi.Span
import cox.pluginapi.Surface
import cox.pluginapi.TerminalCaps
import cox.pluginapi.UiCaps
import cox.pluginapi.Widget
import cox.protocol.SessionId
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The archive's `cox-session/src/plugin_ui.rs` and `cox/src/plugin_ui.rs` tests over a fake instance. */
class PluginUiTest {
    private val widget = Widget.Text(listOf(listOf(Span("12 turns"))))

    private val declared =
        InitOut(
            tools = listOf(buildJsonObject { put("name", "lint") }, buildJsonObject { put("name", "ungranted") }),
            commands = listOf(CommandDecl("glance", "Count a glance")),
            keys = listOf(KeyDecl("g", "glance")),
            status = listOf(Slot.StatusRight),
            panels = listOf(Slot.Panel, Slot.Overlay),
            renderers =
                listOf("item:assistant_message", "tool:wasm__acme__lint", "tool:wasm__acme__ungranted", "tool:read"),
        )

    private val manifest =
        PluginManifest(
            api = 1u,
            id = "acme",
            version = "0.1.0",
            name = "Acme",
            wasm = "acme.wasm",
            capabilities =
                Capabilities(
                    tools = listOf("lint"),
                    ui =
                        UiCaps(
                            status = true,
                            panel = true,
                            commands = true,
                            render = listOf("item:assistant_message"),
                        ),
                    terminal = TerminalCaps(keys = true),
                ),
        )

    /** The calls the fake plugin took, as `(export, input, gas)`. */
    private val calls = mutableListOf<Triple<String, String, Long>>()

    private fun started(
        manifest: PluginManifest = this.manifest,
        answer: (String) -> String,
    ): Pair<LivePlugins, PluginUi> {
        val instance =
            FakeInstance(EXPORTS) { export, input, gas ->
                if (export == PluginHost.INIT_EXPORT) {
                    AbiJson.encodeToString(InitOut.serializer(), declared).encodeToByteArray()
                } else {
                    calls += Triple(export, input.decodeToString(), gas)
                    answer(export).encodeToByteArray()
                }
            }
        // The grant store's lines, as a session loads a granted plugin with them.
        val live = LivePlugins(Surface.Terminal, grants = { capabilityList(it).toSet() })
        live.load(PluginLoader(FakeEngine(instance)), manifest, ByteArray(0), WasiMounts(false))
        runBlocking { live.start(SessionId.new(), "/w") }
        return live to live.ui()
    }

    private val widgetJson = AbiJson.encodeToString(Widget.serializer(), widget)

    @Test
    fun onlyWhatIsGrantedIsDeclared() {
        val (live, ui) = started { "null" }
        live.use {
            val declare = ui.declares().single()
            // `ui.overlay` was not asked for; `tool:read` is no tool of this plugin and has no `ui.render` line.
            assertEquals(listOf(Slot.StatusRight, Slot.Panel), declare.slots)
            assertEquals(declared.commands, declare.commands)
            assertEquals(declared.keys, declare.keys)
            assertEquals(listOf("item:assistant_message", "tool:wasm__acme__lint"), declare.renderers)
        }
    }

    @Test
    fun aRenderRunsOnTheRenderDeadlineAsGas() =
        runBlocking {
            val (live, ui) = started { widgetJson }
            live.use {
                assertEquals(widget, ui.render("acme", RenderIn(Slot.StatusRight, 24u, 1u)))
                val (export, input, gas) = calls.single()
                assertEquals("cox_render", export)
                val decoded = AbiJson.decodeFromString(RenderIn.serializer(), input)
                assertEquals(RenderIn(Slot.StatusRight, 24u, 1u), decoded)
                assertEquals(CallBudget.gas(Deadlines.RENDER), gas)
            }
        }

    @Test
    fun aRenderThatRunsOutOfGasIsAMiss() =
        runBlocking {
            val (live, ui) = started { throw PluginError.Timeout("cox_render") }
            live.use { assertNull(ui.render("acme", RenderIn(Slot.StatusRight, 24u, 1u))) }
        }

    @Test
    fun aKeyCallsCoxKeyAndACommandCoxCommand() =
        runBlocking {
            val notice = CommandOut.Notice(NoticeLevel.Info, "1 glances")
            val (live, ui) = started { AbiJson.encodeToString(CommandOut.serializer(), notice) }
            live.use {
                assertEquals(notice, ui.command("acme", "glance", "now"))
                assertEquals(notice, ui.key("acme", "glance"))
                assertEquals(listOf("cox_command", "cox_key"), calls.map { it.first })
                val inputs = calls.map { AbiJson.decodeFromString(CommandIn.serializer(), it.second) }
                assertEquals(listOf(CommandIn("glance", "now"), CommandIn("glance")), inputs)
                // A command's five seconds are cut to the plugin's own call budget.
                val cap =
                    live.plugins
                        .single()
                        .host.callCap
                assertEquals(CallBudget.gas(minOf(Deadlines.COMMAND, cap)), calls.first().third)
            }
        }

    @Test
    fun anItemRenderAnswersItsWidgetOrNone() =
        runBlocking {
            val (live, ui) = started { if (calls.size == 1) widgetJson else "null" }
            live.use {
                val input = RenderItemIn("item:assistant_message", null, JsonPrimitive("hi"), 40u)
                assertEquals(widget, ui.renderItem("acme", input))
                assertNull(ui.renderItem("acme", input))
                assertEquals(CallBudget.gas(Deadlines.RENDER), calls.first().third)
            }
        }

    @Test
    fun anUnknownOrStoppedPluginIsNeverCalled() =
        runBlocking {
            val (live, ui) = started { widgetJson }
            live.use {
                assertNull(ui.render("ghost", RenderIn(Slot.StatusRight, 24u, 1u)))
                ui.stop("acme")
                assertNull(ui.render("acme", RenderIn(Slot.StatusRight, 24u, 1u)))
                assertEquals(emptyList(), calls)
                assertEquals(
                    true,
                    live.plugins
                        .single()
                        .host
                        .isStopped(),
                )
            }
        }

    @Test
    fun coxRedrawMarksThePluginOnTheTerminal() {
        val (live, _) = started { "null" }
        live.use {
            val marked = mutableListOf<String>()
            live.redraws.bind { marked += it }
            val reply =
                live.plugins
                    .single()
                    .env
                    .reply("cox_redraw", "cox_command", "null")
            assertEquals(Replies.OK_NULL, reply)
            assertEquals(listOf("acme"), marked)
        }
    }

    private companion object {
        val EXPORTS =
            setOf(PluginHost.INIT_EXPORT, "cox_render", "cox_render_item", "cox_command", "cox_key")
    }
}
