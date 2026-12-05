package cox.config

import cox.protocol.DecideConfig
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import kotlin.test.Test
import kotlin.test.assertEquals

class PluginsConfigTest {
    @Test
    fun eachPluginTableIsHandedOnAsItIsAndTheFixedKeysAreNotTables() =
        scratch { root ->
            val user =
                "[plugins]\nenabled = false\n\n[plugins.decide]\nroute = \"jev\"\nroute_ms = 50\n\n" +
                    "[plugins.jev.risk]\nask_at = 0.4\n\n[plugins.example]\nlabel = \"x\"\n"

            val plugins = root.load(user, null).config.plugins

            assertEquals(false, plugins.enabled)
            assertEquals(DecideConfig(route = "jev", routeMs = 50), plugins.decide)
            val jev = buildJsonObject { putJsonObject("risk") { put("ask_at", 0.4) } }
            val example = buildJsonObject { put("label", JsonPrimitive("x")) }
            assertEquals(mapOf("jev" to jev, "example" to example), plugins.entries)
        }

    @Test
    fun theDefaultsAreTheArchivesAndNoPluginHasATable() =
        scratch { root ->
            val plugins = root.load(null, null).config.plugins

            assertEquals(true, plugins.enabled)
            assertEquals(DecideConfig(), plugins.decide)
            assertEquals(0.6, plugins.decide.minConfidence)
            assertEquals(emptyMap(), plugins.entries)
        }
}
