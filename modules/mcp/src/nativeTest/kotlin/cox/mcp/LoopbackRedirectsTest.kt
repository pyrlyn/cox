package cox.mcp

import cox.provider.HttpCall
import cox.provider.KitTransport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.time.Duration.Companion.seconds

/** Ported from the archive's `auth.rs` callback test, over the kit's loopback server and HTTP client. */
class LoopbackRedirectsTest {
    private val http = KitTransport.platform()

    private suspend fun status(
        url: String,
        body: String? = null,
    ): Int = http.exchange(HttpCall(url, body = body, timeoutS = 5)) { it.status }

    @Test
    fun callbackIgnoresJunkAndWaitsForTheMatchingState() =
        runBlocking(Dispatchers.Default) {
            val listener = LoopbackRedirects().open("good")
            try {
                val waiting = async { listener.query() }
                val base = listener.redirectUri.removeSuffix(CALLBACK_PATH)
                assertEquals(404, status("$base/other?code=evil&state=good"))
                assertEquals(404, status("$base/callback?code=evil&state=good", body = "{}"))
                assertEquals(400, status("$base/callback?code=evil&state=bad"))
                assertEquals(400, status("$base/callback?code=evil"))
                assertFalse(waiting.isCompleted, "junk must not end the wait")

                assertEquals(200, status("$base/callback?code=real&state=good"))
                val query = withTimeout(5.seconds) { waiting.await() }
                assertEquals("real", queryParam(query, "code"))
            } finally {
                listener.close()
            }
        }
}
