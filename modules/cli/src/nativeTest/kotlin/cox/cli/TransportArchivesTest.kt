package cox.cli

import cox.pluginhost.SourceRefused
import cox.protocol.ProviderError
import cox.provider.testkit.FakeReply
import cox.provider.testkit.FakeTransport
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

private const val URL = "https://example.test/demo.tar.gz"
private const val LIMIT = 10L

private fun download(reply: FakeReply): ByteArray =
    runBlocking {
        TransportArchives(FakeTransport(reply)).download(URL, LIMIT)
    }

private fun refusal(reply: FakeReply): String = assertFailsWith<SourceRefused> { download(reply) }.message.orEmpty()

/** The download behind `cox plugin install <https-url>`: what it reads, and what it refuses before the hash check. */
class TransportArchivesTest {
    @Test
    fun aBodyInPiecesIsJoinedInOrder() {
        val reply =
            FakeReply(
                chunks =
                    listOf(
                        "ab".encodeToByteArray(),
                        "cde".encodeToByteArray(),
                        ByteArray(0),
                        "f".encodeToByteArray(),
                    ),
            )

        assertContentEquals("abcdef".encodeToByteArray(), download(reply))
    }

    @Test
    fun aBodyOfExactlyTheLimitIsKept() {
        assertEquals(LIMIT.toInt(), download(FakeReply.body("0123456789", chunkBytes = 3)).size)
    }

    @Test
    fun aBodyPastTheLimitIsRefusedWhateverItDeclared() {
        assertTrue("longer than $LIMIT bytes" in refusal(FakeReply.body("0123456789a", chunkBytes = 4)))
        val lying =
            FakeReply(headers = mapOf("content-length" to "3"), chunks = listOf("0123456789a".encodeToByteArray()))
        assertTrue("longer than $LIMIT bytes" in refusal(lying))
    }

    @Test
    fun aDeclaredLengthPastTheLimitIsRefusedBeforeTheBodyIsRead() {
        val reply = FakeReply(headers = mapOf("content-length" to "11"), hangs = true)

        assertTrue("longer than $LIMIT bytes" in refusal(reply))
    }

    @Test
    fun aStatusThatIsNotASuccessIsRefused() {
        assertTrue("answered 404" in refusal(FakeReply.error(404)))
        assertTrue("answered 302" in refusal(FakeReply.error(302)))
    }

    @Test
    fun aConnectionThatFailsIsARefusalNotACrash() {
        assertTrue("cannot download $URL" in refusal(FakeReply.broken(ProviderError.Network)))
    }

    @Test
    fun theRequestNamesCoxAndNothingElseAboutTheUser() {
        val transport = FakeTransport(FakeReply.body("x"))

        runBlocking { TransportArchives(transport).download(URL, LIMIT) }

        val call = transport.calls.single()
        assertEquals(URL, call.url)
        assertEquals("GET", call.method)
        assertEquals(listOf("User-Agent: cox/$COX_VERSION"), call.headers.map { it.toString() })
    }
}
