package cox.mcp

import cox.protocol.McpServerConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/**
 * A stdio server as a real child: a shell script that answers the handshake, the listing and one call in order (the
 * client numbers its requests from 0), logs to stderr and prints one stray line, as real servers do.
 */
private val SCRIPT =
    """
    read l; echo 'server starting'; echo 'log line' >&2
    echo '{"jsonrpc":"2.0","id":0,"result":{"protocolVersion":"$PROTOCOL_VERSION","capabilities":{"tools":{}},"serverInfo":{"name":"sh","version":"0"}}}'
    read l
    read l; echo '{"jsonrpc":"2.0","id":1,"result":{"tools":[{"name":"echo","inputSchema":{"type":"object"}}]}}'
    read l; echo '{"jsonrpc":"2.0","id":2,"result":{"content":[{"type":"text","text":"echo: hi"}]}}'
    read l
    """.trimIndent()

/** The archive spawned its stdio servers through rmcp's child transport; these run the kit's. */
class ChildServerTest {
    private val launching = platform(launcher = ChildLauncher())

    @Test
    fun aChildServerRoundTripsOverItsPipes() =
        runBlocking(Dispatchers.Default) {
            val servers = mapOf("sh" to McpServerConfig(command = "/bin/sh", args = listOf("-c", SCRIPT)))
            val got = connectAll(servers, ConnectOptions(5.seconds, deferred = false), Auth(), launching)
            assertEquals(emptyList(), got.notices)
            val tool = got.tools.single()
            assertEquals("mcp__sh__echo", tool.spec.name)
            val out = tool.call(json("""{"text":"hi"}"""), cx())
            assertFalse(out.isError, out.text)
            assertEquals("echo: hi", out.text)
            got.clients.forEach { it.close() }
        }

    @Test
    fun aMissingProgramIsANotice() =
        runBlocking(Dispatchers.Default) {
            val servers = mapOf("ghost" to McpServerConfig(command = "/definitely/not/a/server"))
            val got = connectAll(servers, ConnectOptions(2.seconds, deferred = true), Auth(), launching)
            assertTrue(got.clients.isEmpty() && got.tools.isEmpty())
            assertEquals(1, got.notices.size)
            assertTrue(got.notices[0].startsWith("mcp server `ghost` skipped:"), got.notices.toString())
        }
}
