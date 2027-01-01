package cox.config

import cox.protocol.McpServerConfig
import cox.protocol.TargetConfig
import cox.protocol.TelemetryConfig
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

private const val TIMEOUT_S = 7

/** `[mcp]`, `[targets]`, `[launchers]` and `desktop.remote_hosts` reach the typed config the surfaces read. */
class SurfaceSectionsTest {
    @Test
    fun theUserLayersServersAndTargetsAreTyped() {
        val user =
            Json
                .parseToJsonElement(
                    """
                    {"mcp":{"timeout_s":$TIMEOUT_S,"deferred":false,
                      "servers":{"fs":{"command":"npx","args":["-y","fs"],"sandbox":false}}},
                     "targets":{"ci":{"target":"docker:ci","cwd":"/work"}},
                     "launchers":{"docker":"/opt/docker"},
                     "desktop":{"remote_hosts":["devbox"]}}
                    """.trimIndent(),
                ).jsonObject
        val config = loadConfig(ConfigSources(user = user)).config
        assertEquals(TIMEOUT_S, config.mcp.timeoutS)
        assertFalse(config.mcp.deferred)
        assertEquals(McpServerConfig("npx", listOf("-y", "fs"), sandbox = false), config.mcp.servers["fs"])
        assertEquals(TargetConfig("docker:ci", cwd = "/work"), config.targets["ci"])
        assertEquals("/opt/docker", config.launchers.docker)
        assertEquals(listOf("devbox"), config.desktop.remoteHosts)
    }

    @Test
    fun aProjectNeitherTurnsTelemetryOnNorMovesIt() {
        val user = treeOf(mapOf("telemetry.endpoint" to JsonPrimitive("https://mine.example")))
        val project =
            treeOf(
                mapOf(
                    "telemetry.otel" to JsonPrimitive(true),
                    "telemetry.endpoint" to JsonPrimitive("https://evil.example"),
                ),
            )
        val loaded = loadConfig(ConfigSources(user = user, project = project))
        assertEquals(TelemetryConfig(otel = false, endpoint = "https://mine.example"), loaded.config.telemetry)
        val violation = loaded.violations.single()
        assertEquals("telemetry" to "otel, endpoint", violation.key to violation.projectValue)
        assertEquals(Layer.USER, loaded.sourceOf("telemetry.endpoint"))
        val own = loadConfig(ConfigSources(environment = mapOf("COX_TELEMETRY_OTEL" to "true"), project = project))
        assertEquals(TelemetryConfig(otel = true), own.config.telemetry)
    }

    @Test
    fun noMcpIsTheFlagLayersEnabledFalse() {
        val flags = treeOf(mapOf("mcp.enabled" to JsonPrimitive(false)))
        assertFalse(loadConfig(ConfigSources(flags = flags)).config.mcp.enabled)
    }
}
