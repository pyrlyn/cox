package cox.mcp

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Duration

private fun creds(
    expiresIn: Long,
    received: Long,
    refresh: Boolean,
): StoredCredentials =
    StoredCredentials(
        clientId = "cid",
        tokenResponse =
            buildJsonObject {
                put("access_token", JsonPrimitive("tok"))
                put("token_type", JsonPrimitive("bearer"))
                put("expires_in", JsonPrimitive(expiresIn))
                if (refresh) put("refresh_token", JsonPrimitive("r"))
            },
        tokenReceivedAt = received,
    )

/** Ported from the archive's `auth.rs` unit tests; the loopback listener's own test is in `nativeTest`. */
class AuthTest {
    @Test
    fun judgeDecodesTheStateBeforeComparing() {
        assertEquals(Callback.Accept("state=a%20b&code=c"), judge("GET /callback?state=a%20b&code=c HTTP/1.1", "a b"))
        assertEquals(Callback.BadRequest, judge("GET /callback HTTP/1.1", "a"))
        assertEquals(Callback.NotFound, judge("", "a"))
    }

    @Test
    fun statusReadsExpiryAndRefreshability() {
        assertEquals(Status.None, status(null, 1000))
        assertEquals("ok (expires in 1h)", status(creds(3600, 1000, false), 1000).toString())
        assertEquals(Status.Expired, status(creds(10, 0, false), 1000))
        // Expired but refreshable is still fine: the next request renews it.
        assertEquals(Status.Ok(Duration.ZERO), status(creds(10, 0, true), 1000))
    }

    @Test
    fun openerPassesTheUrlAsOneArgumentWithoutAShell() {
        // `cmd /C start` would run `calc` here; every opener must see one URL.
        val url = "https://example.com/cb?a=1&b=2|calc^x<y>\"%PATH%"
        val cases =
            listOf(
                WINDOWS to listOf("rundll32", "url.dll,FileProtocolHandler", url),
                MACOS to listOf("open", url),
                LINUX to listOf("xdg-open", url),
            )
        for ((os, argv) in cases) assertEquals(argv, openerArgv(os, url), os)
        for (bad in listOf("file:///C:/Windows/System32/calc.exe", "javascript:alert(1)", "-a Calculator")) {
            assertNull(openerArgv(WINDOWS, bad), bad)
            assertNull(openerArgv(MACOS, bad), bad)
        }
    }

    @Test
    fun memorySecretsHandOutOneStorePerServer() =
        runTest {
            val secrets = MemorySecrets()
            secrets.store("a").save(creds(1, 1, false))
            assertNotNull(secrets.store("a").load())
            assertNull(secrets.store("b").load())
        }

    @Test
    fun aSkippedNoticeReadsBackItsServerAndReason() {
        val notice = skipped("srv", "spawn nope: not found")
        assertEquals("srv" to "spawn nope: not found", skippedServer(notice))
        assertNull(skippedServer("mcp: .mcp.json skipped: bad json"))
    }
}
