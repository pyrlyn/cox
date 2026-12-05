package cox.pluginhost

import cox.pluginapi.Limits
import cox.pluginapi.PluginManifest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

class PluginLoaderTest {
    private val manifest =
        PluginManifest(
            api = 1u,
            id = "example",
            version = "0.1.0",
            name = "Example",
            wasm = "example.wasm",
            limits = Limits(memoryMib = 2u, callMs = 50u),
        )

    @Test
    fun theManifestDecidesTheCapsAndWasi() {
        val engine = FakeEngine()

        PluginLoader(engine).load(manifest.copy(wasi = true), ByteArray(0)).use { host ->
            assertEquals("example", host.id)
            assertEquals(50.milliseconds, host.callCap)
        }

        val setup = assertNotNull(engine.setup)
        assertEquals("example", setup.pluginId)
        assertEquals(2L * 1024 * 1024, setup.memoryBytes)
        assertEquals(100_000_000, setup.setupGas)
        assertTrue(setup.wasi.wasi)
        PluginLoader(engine).load(manifest, ByteArray(0)).close()
        assertFalse(assertNotNull(engine.setup).wasi.wasi, "WASI is off unless the manifest asks for it")
    }

    @Test
    fun grantedMountsReachTheEngineAndTurnWasiOn() {
        val engine = FakeEngine()
        val mounts = WasiMounts(true, listOf(Mount("/ws", "/workspace", readOnly = true)))

        PluginLoader(engine).load(manifest, ByteArray(0), mounts = mounts).close()

        val setup = assertNotNull(engine.setup)
        assertEquals(mounts, setup.wasi)
    }

    @Test
    fun aManifestThatFailsValidationIsRefusedBeforeTheEngineSeesIt() {
        val engine = FakeEngine()

        val bad =
            assertFailsWith<PluginError.Manifest> { PluginLoader(engine).load(manifest.copy(id = "Bad"), ByteArray(0)) }
        assertFailsWith<PluginError.Manifest> { PluginLoader(engine).load(manifest.copy(api = 2u), ByteArray(0)) }

        assertEquals("plugin manifest is invalid: plugin id \"Bad\" must match ^[a-z][a-z0-9-]{1,23}$", bad.message)
        assertNull(engine.setup)
    }

    @Test
    fun aPackageWithoutAModuleHasNothingToLoad() {
        assertFailsWith<PluginError.Manifest> {
            PluginLoader(
                FakeEngine(),
            ).load(manifest.copy(wasm = null), ByteArray(0))
        }
    }

    @Test
    fun aModuleWithoutCoxInitIsRefused() {
        val engine = FakeEngine(FakeInstance(exports = setOf("cox_render")))

        val missing = assertFailsWith<PluginError.MissingExport> { PluginLoader(engine).load(manifest, ByteArray(0)) }

        assertEquals("cox_init", missing.export)
    }

    @Test
    fun withoutAnEngineEveryLoadSaysPluginsAreNotAvailable() {
        val loader = PluginLoader(null)

        val unavailable = assertFailsWith<PluginError.Unavailable> { loader.load(manifest, ByteArray(0)) }

        assertFalse(loader.available)
        assertEquals("plugins are not available on this platform yet", unavailable.message)
    }
}
