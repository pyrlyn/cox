package cox.pluginhost

import cox.pluginapi.AbiJson
import cox.pluginapi.InitIn
import cox.pluginapi.Slot
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The archive's plugins, loaded from their own `plugin.toml` and run through the host as cox runs them: the
 * kernel, the call sequence, the worker and gas.
 */
class PluginFixturesTest {
    private val loader = PluginLoader()
    private val init = AbiJson.decodeFromString(InitIn.serializer(), Payloads.INIT.decodeToString())

    private fun load(
        fixture: PluginFixture,
        hostFunctions: HostFunctions = HostFunctions.stubs(),
    ): PluginHost = loader.load(fixture.manifest(), fixture.bytes(), hostFunctions)

    @Test
    fun everyFixtureLinksAgainstTheStubsAndInitializesWithTheRealHostFunctions() =
        runBlocking<Unit> {
            assertTrue(loader.available)
            for (fixture in PluginFixture.entries) {
                load(fixture).close()
                load(fixture, fixture.hostFunctions()).use { host -> host.init(init) }
            }
        }

    @Test
    fun aStubbedHostFunctionIsAnErrorThePluginSees() =
        runBlocking<Unit> {
            // The example reads its counters from kv in `cox_init`, and fails the call when kv refuses.
            val refused =
                load(PluginFixture.EXAMPLE).use { host ->
                    assertFailsWith<PluginError.Trap> { host.init(init) }
                }

            assertEquals("`cox_kv_get` is not available in this cox", refused.detail)
        }

    @Test
    fun everyExportedCallSucceeds() =
        runBlocking<Unit> {
            for (fixture in PluginFixture.entries) {
                load(fixture, fixture.hostFunctions()).use { host ->
                    for (call in PluginCall.entries) {
                        // An export the plugin does not have answers null; every other one must answer.
                        host.call(Lane.CONTROL, call.export, call.input, host.callCap)
                    }
                }
            }
        }

    @Test
    fun theExamplePluginsCountTurnsAndFailuresIntoTheirStatus() =
        runBlocking<Unit> {
            for (fixture in listOf(PluginFixture.EXAMPLE, PluginFixture.EXAMPLE_GO)) {
                val kv = ScratchKv()
                load(fixture, fixture.hostFunctions(kv)).use { host ->
                    host.init(init)
                    host.call(Lane.EVENT, PluginCall.EVENT.export, PluginCall.EVENT.input, Deadlines.EVENTS)
                    host.call(Lane.CONTROL, PluginCall.HOOK.export, PluginCall.HOOK.input, host.callCap)

                    val status =
                        host.call(
                            Lane.CONTROL,
                            PluginCall.RENDER.export,
                            PluginCall.RENDER.input,
                            host.callCap,
                        )

                    assertTrue("turns 16 · failed tools 1" in assertNotNull(status).decodeToString(), "$fixture")
                }
                // The counters went through the real `cox_kv_put`, as compact JSON.
                assertEquals(
                    setOf("1", "16"),
                    kv.values.values
                        .map { it.decodeToString() }
                        .toSet(),
                    "$fixture",
                )
            }
        }

    @Test
    fun theExamplePluginDeclaresItsStatusAndCommandAtInit() =
        runBlocking<Unit> {
            val declared =
                load(PluginFixture.EXAMPLE, PluginFixture.EXAMPLE.hostFunctions()).use { host ->
                    host.init(init)
                }

            assertEquals(listOf(Slot.StatusRight), declared.status)
            assertEquals(listOf("reset"), declared.commands.map { it.name })
        }

    @Test
    fun aGuestGetsTheRealKvRepliesThroughItsImport() =
        runBlocking<Unit> {
            val kv = ScratchKv().apply { values["test" to "turns"] = "16".encodeToByteArray() }
            val functions = HostEnv("test", granted = setOf("kv"), services = HostServices(kv = kv)).functions()
            val tooLong = "\"${"k".repeat(KvFunctions.MAX_KEY_BYTES + 1)}\""

            loader.load(TEST_MANIFEST, GuestModules.FAILURES, functions).use { host ->
                suspend fun relay(key: String) =
                    host.call(Lane.CONTROL, "host", key.encodeToByteArray(), host.callCap)?.decodeToString()

                assertEquals("""{"Ok":16}""", relay("\"turns\""))
                assertEquals("""{"Ok":null}""", relay("\"absent\""))
                assertEquals("""{"Err":{"kind":"too_large","limit":256}}""", relay(tooLong))
            }
        }

    @Test
    fun theGoPluginNeedsTheWasiItsManifestAsksFor() {
        val withoutWasi = PluginFixture.EXAMPLE_GO.manifest().replace("wasi = true", "wasi = false")

        val refused =
            assertFailsWith<PluginError.Load> {
                loader.load(withoutWasi, PluginFixture.EXAMPLE_GO.bytes())
            }

        assertTrue("wasi_snapshot_preview1" in refused.message.orEmpty(), refused.message)
    }
}
