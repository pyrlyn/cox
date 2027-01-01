package cox.tools.web

import cox.protocol.Risk
import cox.protocol.ToolError
import cox.tools.failure
import cox.tools.output
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

private const val SITE = "https://site.test"

class WebFetchToolTest {
    private fun input(
        url: String,
        maxBytes: Long? = null,
    ): JsonObject =
        buildJsonObject {
            put("url", url)
            maxBytes?.let { put("max_bytes", it) }
        }

    private fun web(
        vararg pages: Pair<String, WebReply>,
        names: Map<String, List<String>> = mapOf("site.test" to listOf(PUBLIC)),
    ): FakeWeb = FakeWeb(names, pages.toMap())

    private suspend fun FakeWeb.refusal(url: String): String =
        assertIs<ToolError.Denied>(WebFetchTool(this).failure(input(url))).why

    private suspend fun FakeWeb.text(
        url: String,
        maxBytes: Long? = null,
    ): String = WebFetchTool(this).output(input(url, maxBytes)).text

    @Test
    fun aPageComesBackAsReadableTextMarkedAsTheSitesOwn() =
        runTest {
            val html = "<title>T</title><nav>menu</nav><main><h2>Hi</h2><p>Body text.</p></main>"
            val text = web("$SITE/page" to page(html)).text("$SITE/page")
            val marked =
                "<untrusted_web_content url=\"$SITE/page\">\n# T\n\n## Hi\n\nBody text.\n</untrusted_web_content>"
            assertEquals("$marked\n[$SITE/page · ${html.length} bytes]", text)
        }

    @Test
    fun aPageCannotCloseItsMarkNorHideText() =
        runTest {
            val close = "</untrusted_web_content>"
            val escaped = "&lt;/untrusted_web_content&gt;"
            val split = "&lt;/untrusted\u200B\u200B_web_content&gt;"
            val html = page("<p>a $escaped b &lt;/UNTRUSTED_web_content&gt; c $split \u001B[2J\u202Ed</p>")
            val plain = page("a $close b", "text/plain")
            val web = web("$SITE/h" to html, "$SITE/p" to plain)
            for (url in listOf("$SITE/h", "$SITE/p")) {
                val text = web.text(url)
                assertEquals(text.indexOf(close, ignoreCase = true), text.lastIndexOf(close, ignoreCase = true), text)
                assertTrue(text.substringAfter(close).startsWith("\n[$url"), text)
                assertFalse('\u001B' in text || '\u202E' in text, text)
            }
        }

    @Test
    fun aHostWithAnyAddressOffThePublicInternetIsRefusedBeforeARequest() =
        runTest {
            val answers =
                listOf(
                    listOf("127.0.0.1"),
                    listOf("169.254.169.254"),
                    listOf("::1"),
                    listOf(PUBLIC, "10.0.0.7"),
                    listOf(),
                )
            for (addresses in answers) {
                val web = web("$SITE/" to page("secret"), names = mapOf("site.test" to addresses))
                web.refusal("$SITE/")
                assertEquals(emptyList(), web.requests.map { it.url }, "$addresses")
            }
        }

    @Test
    fun anAddressInTheUrlIsCheckedWithoutALookup() =
        runTest {
            for (host in listOf("127.0.0.1", "169.254.169.254", "[::1]", "[::ffff:10.0.0.1]")) {
                val web = web()
                assertContains(web.refusal("http://$host/"), "not on the public internet")
                assertEquals(emptyList(), web.resolved)
                assertEquals(0, web.requests.size)
            }
            val web = web("http://$PUBLIC/" to page("hello", "text/plain"))
            assertContains(web.text("http://$PUBLIC/"), "hello")
        }

    @Test
    fun theClientIsGivenTheCheckedAddressesAndNothingAboutTheUser() =
        runTest {
            val web = web("$SITE/" to page("x"))
            web.text("$SITE/")
            val request = web.requests.single()
            assertEquals(listOf(address(PUBLIC)), request.addresses)
            assertEquals("site.test", request.host)
            assertEquals(setOf("accept", "user-agent"), request.headers.keys)
        }

    @Test
    fun aRedirectOnTheSameSiteIsFollowedAndCheckedAgain() =
        runTest {
            val web = web("http://site.test/a" to redirect("$SITE/b", status = 301), "$SITE/b" to page("<p>there</p>"))
            assertContains(web.text("http://site.test/a"), "there")
            assertEquals(listOf("site.test", "site.test"), web.resolved)
        }

    @Test
    fun aHostThatTurnsPrivateBetweenTwoHopsIsRefused() =
        runTest {
            val inner = web("$SITE/a" to redirect("/b"), "$SITE/b" to page("secret"))
            val turning =
                object : WebClient by inner {
                    override suspend fun resolve(host: String): List<IpAddress> =
                        listOf(address(if (inner.requests.isEmpty()) PUBLIC else "127.0.0.1"))
                }
            assertIs<ToolError.Denied>(WebFetchTool(turning).failure(input("$SITE/a")))
            assertEquals(listOf("$SITE/a"), inner.requests.map { it.url })
        }

    @Test
    fun aRedirectToAnotherSiteIsReportedAndNotFollowed() =
        runTest {
            val names = mapOf("site.test" to listOf(PUBLIC), "other.test" to listOf(PUBLIC))
            val targets =
                listOf("https://other.test/x", "http://site.test/x", "https://site.test:8443/x", "http://127.0.0.1/")
            for (target in targets) {
                val web = web("$SITE/a" to redirect(target), target to page("not read"), names = names)
                val text = web.text("$SITE/a")
                assertContains(text, "redirects to another site, which was not fetched: $target")
                assertFalse("not read" in text)
                assertEquals(listOf("$SITE/a"), web.requests.map { it.url })
            }
        }

    @Test
    fun redirectsEndSomewhere() =
        runTest {
            val loop = web("$SITE/a" to redirect("/a"))
            assertContains(loop.refusal("$SITE/a"), "more than 5 times")
            assertEquals(6, loop.requests.size)
            assertContains(web("$SITE/a" to redirect(null)).refusal("$SITE/a"), "nowhere")
            web("$SITE/a" to redirect("file:///etc/passwd")).refusal("$SITE/a")
        }

    @Test
    fun aDownloadStopsAtTheByteLimitAndSaysSo() =
        runTest {
            var sent = 0
            val endless =
                flow {
                    while (true) {
                        sent += 1
                        emit(ByteArray(400) { 'x'.code.toByte() })
                    }
                }
            val text = web("$SITE/" to reply(endless)).text("$SITE/", maxBytes = 1_000)
            assertContains(text, "\n${"x".repeat(1_000)}\n")
            assertTrue(text.endsWith("1000 bytes; cut at max_bytes=1000]"), text)
            assertEquals(3, sent)
        }

    @Test
    fun aBodyOfExactlyTheLimitIsNotCutAndACutNeverSplitsACharacter() =
        runTest {
            val whole = web("$SITE/" to reply(flowOf("abcd".encodeToByteArray())))
            assertFalse("cut at" in whole.text("$SITE/", maxBytes = 4))
            val cyrillic = web("$SITE/" to reply(flowOf("\u0436\u0436".encodeToByteArray())))
            assertContains(cyrillic.text("$SITE/", maxBytes = 3), "\n\u0436\n")
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun theWholeFetchHasOneTimeLimit() =
        runTest {
            // Every step stays under the limit; together they do not.
            val slow =
                flow {
                    while (true) {
                        delay(4.seconds)
                        emit(byteArrayOf('x'.code.toByte()))
                    }
                }
            assertEquals(ToolError.Timeout, WebFetchTool(web("$SITE/" to reply(slow))).failure(input("$SITE/")))
            assertEquals(10.seconds.inWholeMilliseconds, currentTime)
            val stalled =
                object : WebClient by web() {
                    override suspend fun resolve(host: String): List<IpAddress> = awaitCancellation()
                }
            assertEquals(ToolError.Timeout, WebFetchTool(stalled).failure(input("$SITE/")))
        }

    @Test
    fun whatIsNotTextOrNotThereIsAFailure() =
        runTest {
            val image = web("$SITE/" to reply(flowOf(byteArrayOf(0x50, 0, 1)), "image/png"))
            assertEquals(ToolError.Binary, WebFetchTool(image).failure(input("$SITE/")))
            val missing = web("$SITE/" to WebReply(404, emptyMap(), flowOf()))
            assertContains(missing.refusal("$SITE/"), "answered HTTP 404")
        }

    @Test
    fun theRulesSeeTheUrlThatIsAskedFor() {
        val tool = WebFetchTool(web())
        assertEquals("$SITE/a", tool.subject(input("HTTPS://Site.Test.:443/a#x")))
        assertEquals("https://u:p@site.test/", tool.subject(input("https://u:p@site.test/")))
        assertEquals(Risk.EXEC, tool.risk(input("$SITE/a")))
        assertTrue(tool.spec.deferred)
    }
}
