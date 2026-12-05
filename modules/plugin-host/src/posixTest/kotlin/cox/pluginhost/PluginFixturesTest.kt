package cox.pluginhost

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Every archive plugin decodes, validates, instantiates on kwa and answers `cox_init`, and every call the
 * benchmark times succeeds: the benchmark measures working calls, not failing ones.
 */
class PluginFixturesTest {
    @Test
    fun everyFixtureInitializesWithAndWithoutGas() {
        for (fixture in PluginFixture.entries) {
            val module = fixture.module()
            for (gas in listOf(false, true)) {
                val plugin = GuestPlugin.load(module, gas)
                val init = plugin.call(INIT_EXPORT, Payloads.INIT)
                assertEquals(0, init.code, "$fixture cox_init (gas $gas): ${init.error}")
                assertTrue(init.output.decodeToString().startsWith("{"), "$fixture: ${init.output.decodeToString()}")
            }
        }
    }

    @Test
    fun everyExportedCallSucceeds() {
        for (fixture in PluginFixture.entries) {
            val plugin = GuestPlugin.load(fixture.module(), gas = false)
            plugin.call(INIT_EXPORT, Payloads.INIT)
            for (call in PluginCall.entries.filter { plugin.exports(it.export) }) {
                val result = plugin.call(call.export, call.input)
                assertEquals(0, result.code, "$fixture ${call.export}: ${result.error}")
            }
        }
    }

    @Test
    fun theExamplePluginCountsTurnsAndFailuresIntoItsStatus() {
        val plugin = GuestPlugin.load(PluginFixture.EXAMPLE.module(), gas = true)
        plugin.call(INIT_EXPORT, Payloads.INIT)
        plugin.call(PluginCall.EVENT.export, PluginCall.EVENT.input)
        plugin.call(PluginCall.HOOK.export, PluginCall.HOOK.input)

        val status = plugin.call(PluginCall.RENDER.export, PluginCall.RENDER.input).output.decodeToString()

        assertTrue("turns 16 · failed tools 1" in status, status)
    }

    @Test
    fun theFixturesTheBenchmarkCallsExportWhatItExpects() {
        val exported =
            PluginFixture.entries.associateWith { fixture ->
                val plugin = GuestPlugin.load(fixture.module(), gas = false)
                PluginCall.entries.filter { plugin.exports(it.export) }.toSet()
            }

        assertEquals(PluginCall.entries.toSet(), exported[PluginFixture.EXAMPLE])
        assertEquals(PluginCall.entries.toSet(), exported[PluginFixture.EXAMPLE_GO])
        assertEquals(setOf(PluginCall.INIT, PluginCall.RENDER), exported[PluginFixture.SURFACES])
        assertEquals(setOf(PluginCall.INIT), exported[PluginFixture.CURSOR_CLOUD])
    }
}
