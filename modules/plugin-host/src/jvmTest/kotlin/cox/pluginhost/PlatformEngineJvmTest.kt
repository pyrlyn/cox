package cox.pluginhost

import kotlin.test.Test
import kotlin.test.assertFalse

class PlatformEngineJvmTest {
    @Test
    fun theJvmTargetRunsNoPlugins() {
        assertFalse(PluginLoader().available)
    }
}
