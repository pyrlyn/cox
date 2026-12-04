package cox.provider.sidecar.jvm

import cox.jsonrpc.LineTransport
import cox.protocol.ProviderSection
import cox.provider.sidecar.OpenParams
import cox.provider.sidecar.SidecarConnection
import cox.provider.sidecar.SidecarWire
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private const val EXIT_WAIT_S = 30L
private const val ONE_TOOL_CALL =
    "anthropic-snapshots/cox_provider_anthropic__stream__tests__anthropic_stream_one_tool_call.snap"

/** The jar that ships, started as cox starts it, answering cox's own client over its stdio. */
class EndToEndTest {
    @Test
    fun theShippedJarMakesTheCallAndEndsWhenCoxGoes() =
        runBlocking {
            Vendor(fixture("anthropic/one_tool_call.sse")).use { vendor ->
                val java =
                    ProcessHandle
                        .current()
                        .info()
                        .command()
                        .get()
                val process =
                    ProcessBuilder(java, "-jar", System.getProperty("cox.sidecar.jar"))
                        .redirectError(ProcessBuilder.Redirect.DISCARD)
                        .apply { environment().clear() }
                        .start()
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
                val connection =
                    SidecarConnection({ LineTransport(StdioPipe(process.inputStream, process.outputStream)) }, scope)
                try {
                    val open =
                        OpenParams(SidecarWire.ANTHROPIC, ProviderSection(baseUrl = vendor.baseUrl("")), "sk-test")
                    val events = connection.stream(open, request("claude-sonnet-5")).toList()
                    assertEquals(comparable(snapshot(ONE_TOOL_CALL)), comparable(events))
                    assertEquals("sk-test", vendor.headers["x-api-key"])
                } finally {
                    connection.close()
                    val ended = process.waitFor(EXIT_WAIT_S, TimeUnit.SECONDS)
                    if (!ended) process.destroyForcibly()
                    scope.cancel()
                    assertTrue(ended, "the sidecar outlived its stdin")
                }
                assertFalse(process.isAlive)
                assertTrue(File(System.getProperty("cox.sidecar.jar")).length() > 0)
            }
        }
}
