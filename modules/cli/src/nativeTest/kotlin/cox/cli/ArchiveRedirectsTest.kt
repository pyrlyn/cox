package cox.cli

import cox.pluginhost.SourceRefused
import cox.provider.HttpCall
import cox.provider.HttpReply
import cox.provider.HttpTransport
import cox.provider.testkit.FakeReply
import cox.provider.testkit.FakeTransport
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import loopback.LoopbackServer
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

private const val SOURCE = "https://example.test/demo.tar.gz"
private const val CAP = 10L
private const val MOVED = 302

/** A download follows at most this many redirects, as the archive's did. */
private const val MAX_HOPS = 10

private fun moved(location: String): FakeReply = FakeReply.error(MOVED, "", mapOf("location" to location))

/**
 * The redirects of `cox plugin install <https-url>`: the source was checked for https before a byte was fetched, and
 * a hop that stepped down would undo that for every hop after the first (the archive's `https_redirects`).
 */
@OptIn(ExperimentalAtomicApi::class)
class ArchiveRedirectsTest {
    @Test
    fun aRedirectAwayFromHttpsIsRefusedBeforeItIsFollowed() {
        val transport = FakeTransport(moved("http://example.test/demo.tar.gz"), FakeReply.body("x"))

        val refused =
            assertFailsWith<SourceRefused> { runBlocking { TransportArchives(transport).download(SOURCE, CAP) } }

        assertEquals(
            "refused http://example.test/demo.tar.gz: a redirect away from https:// is refused",
            refused.message,
        )
        assertEquals(1, transport.calls.size)
    }

    @Test
    fun aRedirectThatStaysOnHttpsIsFollowedToTheBytes() {
        val transport =
            FakeTransport(moved("/releases/demo.tar.gz"), moved("https://cdn.example.test/d"), FakeReply.body("x"))

        val bytes = runBlocking { TransportArchives(transport).download(SOURCE, CAP) }

        assertContentEquals("x".encodeToByteArray(), bytes)
        val urls = transport.calls.map { it.url }
        assertEquals(listOf(SOURCE, "https://example.test/releases/demo.tar.gz", "https://cdn.example.test/d"), urls)
    }

    @Test
    fun tenRedirectsAreTheMost() {
        var asked = 0
        val loop =
            object : HttpTransport {
                override suspend fun <T> exchange(
                    call: HttpCall,
                    read: suspend (HttpReply) -> T,
                ): T {
                    asked += 1
                    return read(HttpReply(MOVED, mapOf("location" to "/again"), emptyFlow()))
                }
            }

        val refused = assertFailsWith<SourceRefused> { runBlocking { TransportArchives(loop).download(SOURCE, CAP) } }

        assertEquals("cannot download $SOURCE: too many redirects", refused.message)
        assertEquals(MAX_HOPS + 1, asked)
    }

    // The real downloader must hand each redirect to the check: a client that follows redirects itself would reach
    // the second hop before anything could refuse it.
    @Test
    fun theRealDownloaderDoesNotFollowARedirectOnItsOwn() {
        val requests = AtomicInt(0)
        val refused =
            LoopbackServer {
                val status = if (requests.fetchAndAdd(1) == 0) "302 Found\r\nLocation: /elsewhere" else "200 OK"
                "HTTP/1.1 $status\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".encodeToByteArray()
            }.use { server ->
                assertFailsWith<SourceRefused> {
                    runBlocking { PluginFetchers().archives.download("${server.url}/start", CAP) }
                }
            }

        assertTrue("a redirect away from https:// is refused" in refused.message.orEmpty(), refused.message)
        assertEquals(1, requests.load())
    }
}
