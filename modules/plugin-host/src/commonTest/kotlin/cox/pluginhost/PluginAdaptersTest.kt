package cox.pluginhost

import cox.pluginapi.AbiJson
import cox.pluginapi.Capabilities
import cox.pluginapi.DesktopOut
import cox.pluginapi.InitIn
import cox.pluginapi.InitOut
import cox.pluginapi.KeyDecl
import cox.pluginapi.PluginManifest
import cox.pluginapi.Slot
import cox.pluginapi.Surface
import cox.pluginapi.TabDecl
import cox.protocol.Archive
import cox.protocol.ArchiveId
import cox.protocol.ArchivePut
import cox.protocol.CallId
import cox.protocol.Concurrency
import cox.protocol.HookEvent
import cox.protocol.HookOutcome
import cox.protocol.KV_PLUGIN_LIMIT
import cox.protocol.KV_VALUE_LIMIT
import cox.protocol.Level
import cox.protocol.Providers
import cox.protocol.Risk
import cox.protocol.SessionId
import cox.protocol.ToolCx
import cox.protocol.ToolError
import cox.protocol.ToolException
import cox.protocol.ToolOutput
import cox.protocol.Workspace
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** The archive's `hooks.rs`, `tool.rs` and `live.rs` adapters over a fake instance. */
class PluginAdaptersTest {
    private val manifest =
        PluginManifest(api = 1u, id = "demo", version = "0.1.0", name = "Demo", wasm = "demo.wasm")

    private object NoArchive : Archive {
        override suspend fun put(put: ArchivePut): ArchiveId = ArchiveId.new()

        override suspend fun get(id: ArchiveId): ByteArray = ByteArray(0)
    }

    private fun cx(output: suspend (String) -> Unit = {}): ToolCx =
        ToolCx(SessionId.new(), CallId.new(), Workspace("/w", listOf("/w")), NoArchive, output)

    private fun host(
        exports: Set<String>,
        answer: (String, ByteArray, Long) -> ByteArray,
    ): PluginHost = PluginLoader(FakeEngine(FakeInstance(exports + PluginHost.INIT_EXPORT, answer))).load(manifest, ByteArray(0))

    private fun bytes(text: String): ByteArray = text.encodeToByteArray()

    @Test
    fun aPluginHookHearsOnlyItsGrantedEventsAndGetsTheProtocolsEventName() =
        runBlocking {
            var seen: JsonObject? = null
            val plugin =
                host(setOf(PluginHooks.EXPORT)) { _, input, _ ->
                    seen = AbiJson.parseToJsonElement(input.decodeToString()).jsonObject
                    bytes("""{"type":"block","reason":"no"}""")
                }
            val hooks = PluginHooks("demo", plugin, setOf("hooks:PostToolUse", "kv"), 5.seconds)
            val payload = buildJsonObject { put("tool_name", "bash") }

            assertTrue(hooks.interested(HookEvent.POST_TOOL_USE))
            assertTrue(!hooks.interested(HookEvent.PRE_TOOL_USE))
            assertEquals(HookOutcome.Continue, hooks.run(HookEvent.PRE_TOOL_USE, payload))
            assertEquals(null, seen, "an ungranted event never reaches the guest")

            assertEquals(HookOutcome.Block("no"), hooks.run(HookEvent.POST_TOOL_USE, payload))
            assertEquals(JsonPrimitive("post_tool_use"), seen?.get("event"))
            assertEquals(payload, seen?.get("payload"))
            plugin.close()
        }

    @Test
    fun everyPluginHookFailureIsFailedAndNamesThePlugin() =
        runBlocking {
            val granted = setOf("hooks:Stop")
            val missing = host(emptySet()) { _, _, _ -> ByteArray(0) }
            val garbage = host(setOf(PluginHooks.EXPORT)) { _, _, _ -> bytes("""{"type":"maybe"}""") }
            val trapping = host(setOf(PluginHooks.EXPORT)) { export, _, _ -> throw PluginError.Trap(export, "boom") }

            val outcomes =
                listOf(missing, garbage, trapping).map {
                    PluginHooks("demo", it, granted, 5.seconds).run(HookEvent.STOP, JsonObject(emptyMap()))
                }

            assertEquals(HookOutcome.Failed("plugin demo: grants hooks but has no cox_hook export"), outcomes[0])
            outcomes.forEach { assertTrue((it as HookOutcome.Failed).error.startsWith("plugin demo: "), it.error) }
            assertEquals(HookOutcome.Failed("plugin demo: plugin call `cox_hook` failed: boom"), outcomes[2])
            listOf(missing, garbage, trapping).forEach { it.close() }
        }

    @Test
    fun declaredToolsAreQualifiedDeferredExclusiveAndOnlyGranted() {
        val plugin = host(setOf(WasmTool.EXPORT)) { _, _, _ -> ByteArray(0) }
        val env = HostEnv("demo")
        val specs =
            listOf(
                buildJsonObject { put("name", "zeta") },
                buildJsonObject {
                    put("name", "alpha")
                    put("description", "first")
                    put("risk", "read_only")
                    put("deferred", false)
                    put("concurrency", "parallel")
                },
                buildJsonObject { put("name", "alpha") },
                buildJsonObject { put("name", "secret") },
                buildJsonObject { put("description", "no name") },
            )
        val granted = setOf("tools:alpha", "tools:zeta")

        val (tools, warnings) = WasmTool.declared("demo", plugin, env, granted, specs)

        assertEquals(listOf("wasm__demo__alpha", "wasm__demo__zeta"), tools.map { it.spec.name })
        val alpha = tools.first().spec
        assertEquals("first", alpha.description)
        assertEquals(Risk.READ_ONLY, alpha.risk)
        assertTrue(alpha.deferred)
        assertEquals(Concurrency.EXCLUSIVE, alpha.concurrency)
        val zeta = tools.last().spec
        assertEquals(Risk.WRITE, zeta.risk)
        assertEquals(buildJsonObject { put("type", "object") }, zeta.inputSchema)
        assertEquals("wasm__demo__zeta", tools.last().subject(JsonObject(emptyMap())))
        assertEquals(
            listOf(
                "plugin demo: tool `alpha` dropped: declared twice",
                "plugin demo: tool `secret` dropped: not granted",
            ),
            warnings.take(2),
        )
        assertTrue(warnings.last().startsWith("plugin demo: a tool spec is not valid: "), warnings.last())
        plugin.close()
    }

    @Test
    fun aToolCallAnswersStreamsItsLinesAndMapsTheFailures() =
        runBlocking {
            val engine =
                FakeEngine(
                    FakeInstance(setOf(PluginHost.INIT_EXPORT, WasmTool.EXPORT)) { _, input, _ ->
                        val call = AbiJson.parseToJsonElement(input.decodeToString()).jsonObject
                        when (call["input"]?.jsonObject?.get("mode")?.let { (it as JsonPrimitive).content }) {
                            "slow" -> throw PluginError.Timeout(WasmTool.EXPORT)
                            "junk" -> bytes("[]")
                            else -> bytes("""{"text":"ran","is_error":true,"structured":{"x":1}}""")
                        }
                    },
                )
            val plugin = PluginLoader(engine).load(manifest, ByteArray(0))
            val env = HostEnv("demo")
            val tool = WasmTool.declared("demo", plugin, env, setOf("tools:t"), listOf(buildJsonObject { put("name", "t") })).first.single()
            fun mode(m: String) = buildJsonObject { put("mode", m) }

            assertEquals(ToolOutput("ran", isError = true), tool.call(mode("ok"), cx()))
            assertIs<ToolError.Timeout>(assertFailsWith<ToolException> { tool.call(mode("slow"), cx()) }.error)
            val junk = tool.call(mode("junk"), cx())
            assertTrue(junk.isError && junk.text.startsWith("wasm__demo__t: plugin payload is not"), junk.text)

            plugin.stop()
            val removed = assertFailsWith<ToolException> { tool.call(mode("ok"), cx()) }.error
            assertEquals(ToolError.Denied(WasmTool.REMOVED), removed)
            plugin.close()
        }

    @Test
    fun aToolsProgressLinesReachTheCallAndOnlyWhileItRuns() =
        runBlocking {
            val env = HostEnv("demo")
            val output = env.functions()[HostImport(HostFunctions.HOST_MODULE, "cox_output")]!!
            val instance =
                FakeInstance(setOf(PluginHost.INIT_EXPORT, WasmTool.EXPORT)) { export, _, _ ->
                    output.invoke(HostCall("demo", export), bytes("\"halfway\""))
                    bytes("""{"text":"done"}""")
                }
            val plugin = PluginLoader(FakeEngine(instance)).load(manifest, ByteArray(0))
            val tool = WasmTool.declared("demo", plugin, env, setOf("tools:t"), listOf(buildJsonObject { put("name", "t") })).first.single()
            val lines = ArrayList<String>()

            assertEquals(ToolOutput("done", isError = false), tool.call(JsonObject(emptyMap()), cx { lines += it }))
            assertEquals(listOf("halfway"), lines)
            plugin.close()
        }

    @Test
    fun aPluginThatFailsToStartIsDroppedWithAWarning() =
        runBlocking {
            val fine = FakeEngine(FakeInstance { _, _, _ -> bytes("{}") })
            val broken = FakeEngine(FakeInstance { export, _, _ -> throw PluginError.Trap(export, "no") })
            LivePlugins(Surface.Terminal).use { live ->
                live.load(PluginLoader(fine), manifest, ByteArray(0), GrantedLines.MANIFEST, HostServices(), WasiMounts(false))
                live.load(
                    PluginLoader(broken),
                    manifest.copy(id = "other"),
                    ByteArray(0),
                    GrantedLines.MANIFEST,
                    HostServices(),
                    WasiMounts(false),
                )

                val warnings = live.start(SessionId.new(), "/w")

                assertEquals(listOf("plugin other failed to start: plugin call `cox_init` failed: no"), warnings)
                assertEquals(listOf("demo"), live.plugins.map { it.id })
            }
        }

    @Test
    fun initSeesTheSessionAndWhatCannotWorkOnTheSurfaceIsDroppedWithANotice() =
        runBlocking {
            var input: InitIn? = null
            val declared =
                InitOut(
                    keys = listOf(KeyDecl("g", "go")),
                    status = listOf(Slot.StatusLeft, Slot.DesktopInspector),
                    desktop = DesktopOut(inspector = TabDecl("Glance", "eye")),
                )
            val engine =
                FakeEngine(
                    FakeInstance { _, bytes, _ ->
                        input = AbiJson.decodeFromString(InitIn.serializer(), bytes.decodeToString())
                        AbiJson.encodeToString(InitOut.serializer(), declared).encodeToByteArray()
                    },
                )
            LivePlugins(Surface.Headless).use { live ->
                live.load(PluginLoader(engine), manifest, ByteArray(0), GrantedLines.MANIFEST, HostServices(), WasiMounts(false))
                val session = SessionId.new()

                assertEquals(emptyList(), live.start(session, "/w"))

                assertEquals(session.value, input?.session?.id)
                val out = live.plugins.single().init!!
                assertEquals(InitOut(), out)
                val notice = live.takeNotices().single()
                assertEquals(Level.INFO, notice.first)
                assertEquals(
                    "plugin demo: dropped contributions unavailable on headless: keys, ui, desktop.inspector",
                    notice.second,
                )
            }
        }

    @Test
    fun aPluginWhoseNetReachesAProviderHostIsRefused() {
        fun net(vararg hosts: String) = manifest.copy(capabilities = Capabilities(net = hosts.toList()))

        assertEquals("api.anthropic.com", providerHostInNet(net("api.anthropic.com"), Providers()))
        assertEquals("api.openai.com", providerHostInNet(net("*.openai.com"), Providers()))
        assertEquals(null, providerHostInNet(net("api.github.com"), Providers()))
    }

    @Test
    fun theStoreAndTheHostAgreeOnTheKvQuotas() {
        assertEquals(KV_VALUE_LIMIT, PluginKv.VALUE_LIMIT)
        assertEquals(KV_PLUGIN_LIMIT, PluginKv.PLUGIN_LIMIT)
    }
}
