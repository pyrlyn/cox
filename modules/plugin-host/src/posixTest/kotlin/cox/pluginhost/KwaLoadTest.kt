package cox.pluginhost

import cox.pluginapi.Limits
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** What fails a load on kwa before any call: the module, its imports, its memory and its manifest. */
class KwaLoadTest {
    private val loader = PluginLoader()
    private val manifest = TEST_MANIFEST

    @Test
    fun aModuleWithoutInitDoesNotLoad() {
        assertFailsWith<PluginError.MissingExport> { loader.load(manifest, GuestModules.NO_INIT) }
    }

    @Test
    fun aMemoryThatStartsOverTheCapDoesNotLoad() {
        assertFailsWith<PluginError.Load> { loader.load(manifest, GuestModules.BIG_MEMORY) }

        loader.load(manifest.copy(limits = Limits(memoryMib = 32u)), GuestModules.BIG_MEMORY).close()
    }

    @Test
    fun anImportOutsideTheKernelFailsTheLoad() {
        val refused = assertFailsWith<PluginError.Load> { loader.load(manifest, GuestModules.UNKNOWN_KERNEL_IMPORT) }

        assertTrue("Invalid function import from extism:host/env: no_such_function" in refused.message.orEmpty())
    }

    @Test
    fun wasiLinksOnlyWhenTheManifestAsksAndShowsNoEnvironment() =
        runBlocking<Unit> {
            assertFailsWith<PluginError.Load> { loader.load(manifest, GuestModules.WASI) }

            loader.load(manifest.copy(wasi = true), GuestModules.WASI).use { host ->
                // The guest returns how many variables and arguments it sees; non-zero would fail the call.
                val output = host.call(Lane.CONTROL, PluginHost.INIT_EXPORT, ByteArray(0), 1.seconds)

                assertContentEquals(ByteArray(0), output)
            }
        }

    @Test
    fun aManifestThatDoesNotParseOrValidateIsRefused() {
        assertFailsWith<PluginError.Manifest> { loader.load("api = 1\nid = ", GuestModules.FAILURES) }
        assertFailsWith<PluginError.Manifest> {
            loader.load(
                "api = 1\nid = \"Bad\"\nversion = \"1\"\nname = \"n\"\nwasm = \"t.wasm\"\n",
                GuestModules.FAILURES,
            )
        }
        assertFailsWith<PluginError.Manifest> {
            loader.load(
                "api = 1\nid = \"test\"\nversion = \"1\"\nname = \"n\"\nwasm = \"t.wasm\"\nsurprise = 1\n",
                GuestModules.FAILURES,
            )
        }
    }

    @Test
    fun aModuleThatDoesNotDecodeIsRefused() {
        assertFailsWith<PluginError.Load> { loader.load(manifest, "not wasm".encodeToByteArray()) }
    }
}
