package cox.pluginhost

import cox.pluginapi.Limits
import cox.pluginapi.PluginManifest
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/** The manifest every test module loads under. */
internal val TEST_MANIFEST = PluginManifest(api = 1u, id = "test", version = "0.1.0", name = "Test", wasm = "t.wasm")

/** How a call ends on kwa: the archive's `host.rs` tests and extism's call sequence, on [GuestModules]. */
class KwaHostTest {
    private val loader = PluginLoader()
    private val manifest = TEST_MANIFEST
    private val input = "{\"greeting\":\"hi\"}".encodeToByteArray()

    private fun failures(
        hostFunctions: HostFunctions = HostFunctions.stubs(),
        limits: Limits = Limits(),
    ): PluginHost = loader.load(manifest.copy(limits = limits), GuestModules.FAILURES, hostFunctions)

    private suspend fun PluginHost.run(export: String): ByteArray? = call(Lane.CONTROL, export, input, 1.seconds)

    @Test
    fun theInputReachesTheGuestAndItsOutputComesBack() =
        runBlocking<Unit> {
            failures().use { host -> assertContentEquals(input, host.run(PluginHost.INIT_EXPORT)) }
        }

    @Test
    fun aTrapFailsTheCallAndTheWorkerServesTheNextOne() =
        runBlocking<Unit> {
            failures().use { host ->
                val trap = assertFailsWith<PluginError.Trap> { host.run("trap") }

                assertEquals("unreachable", trap.detail)
                assertContentEquals(input, host.run(PluginHost.INIT_EXPORT))
            }
        }

    @Test
    fun anErrorThePluginSetsIsItsMessageWhateverItReturns() =
        runBlocking<Unit> {
            failures().use { host ->
                assertEquals("it broke", assertFailsWith<PluginError.Trap> { host.run("fail") }.detail)
                assertEquals("it broke", assertFailsWith<PluginError.Trap> { host.run("fail_quietly") }.detail)
                assertEquals(
                    "Returned non-zero exit code: 3",
                    assertFailsWith<PluginError.Trap> { host.run("exit_code") }.detail,
                )
                assertContentEquals(input, host.run(PluginHost.INIT_EXPORT), "the next call starts without the error")
            }
        }

    @Test
    fun aRunawayCallStopsWhenItsGasRunsOut() =
        runBlocking<Unit> {
            failures(limits = Limits(callMs = 30_000u)).use { host ->
                val started = TimeSource.Monotonic.markNow()

                assertFailsWith<PluginError.Timeout> { host.call(Lane.CONTROL, "spin", input, Deadlines.RENDER) }

                assertTrue(started.elapsedNow() < 10.seconds, "${started.elapsedNow()}")
                assertContentEquals(input, host.run(PluginHost.INIT_EXPORT))
            }
        }

    @Test
    fun theGuestMemoryCannotGrowPastItsCap() =
        runBlocking<Unit> {
            failures(limits = Limits(memoryMib = 2u)).use { host ->
                // kwa refuses the grow as WebAssembly does, with -1, which this guest returns.
                val refused = assertFailsWith<PluginError.Trap> { host.run("grow") }

                assertEquals("Returned non-zero exit code: -1", refused.detail)
                assertContentEquals(input, host.run(PluginHost.INIT_EXPORT))
            }
        }

    @Test
    fun theKernelCannotGrowPastTheCapEither() =
        runBlocking<Unit> {
            failures().use { host ->
                assertFailsWith<PluginError.OutOfMemory> { host.run("hog") }
                assertContentEquals(input, host.run(PluginHost.INIT_EXPORT))
            }
        }

    @Test
    fun anExportExtismWouldNotCallIsAbsent() =
        runBlocking<Unit> {
            failures().use { host ->
                assertNull(host.run("cox_render"))
                assertNull(host.run("takes_a_parameter"))
                assertNull(host.run("returns_i64"))
            }
        }

    @Test
    fun aCoxImportGoesThroughTheSeamWithTheCallItServes() =
        runBlocking<Unit> {
            failures().use { host ->
                assertEquals(
                    """{"Err":{"kind":"failed","message":"`cox_kv_get` is not available in this cox"}}""",
                    host.run("host")?.decodeToString(),
                )
            }

            val kvGet = HostImport(HostFunctions.HOST_MODULE, "cox_kv_get")
            val seen = ArrayList<String>()
            val filled =
                HostFunctions.stubs().with(kvGet) { call, argument ->
                    seen += "${call.pluginId} ${call.export} ${argument.decodeToString()}"
                    HostReplies.ok()
                }
            failures(filled).use { host -> assertEquals("""{"Ok":null}""", host.run("host")?.decodeToString()) }

            assertEquals(listOf("test host {\"greeting\":\"hi\"}"), seen)
        }
}
