package cox.provider

import cox.protocol.ProviderError
import cox.protocol.ProviderException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class HttpErrorsTest {
    @Test
    fun theStatusesOfBothFamiliesMapToOneTaxonomy() {
        assertEquals(ProviderError.Auth, HttpErrors.map(401, "{}", null))
        assertEquals(ProviderError.Auth, HttpErrors.map(403, "{}", null))
        assertEquals(ProviderError.RateLimited(30), HttpErrors.map(429, "{}", 30))
        assertEquals(ProviderError.RateLimited(null), HttpErrors.map(429, "{}", null))
        for (status in listOf(500, 502, 503, 504, 529)) {
            assertEquals(ProviderError.Overloaded, HttpErrors.map(status, "{}", null), "$status")
        }
        assertEquals(ProviderError.BadRequest("{}"), HttpErrors.map(404, "{}", null))
    }

    @Test
    fun aTooLongPromptNamesItsSizeAndTheLimit() {
        val anthropic =
            """{"type":"error","error":{"type":"invalid_request_error",""" +
                """"message":"prompt is too long: 250000 tokens > 200000 maximum"}}"""
        val ollama =
            """{"error":{"message":"input length exceeds context length: 40000 tokens > 32768 maximum",""" +
                """"type":"invalid_request_error"}}"""

        assertEquals(ProviderError.ContextTooLong(max = 200_000, got = 250_000), HttpErrors.map(400, anthropic, null))
        assertEquals(ProviderError.ContextTooLong(max = 32_768, got = 40_000), HttpErrors.map(400, ollama, null))
        assertEquals(ProviderError.ContextTooLong(max = 32_768, got = 40_000), HttpErrors.map(413, ollama, null))
    }

    @Test
    fun anyOtherBadRequestKeepsItsMessage() {
        val body = """{"error":{"message":"max_tokens: 4096 > 2048","type":"invalid_request_error"}}"""

        assertEquals(ProviderError.BadRequest("max_tokens: 4096 > 2048"), HttpErrors.map(400, body, null))
        assertNull(HttpErrors.contextTooLong("too long, no numbers"))
        assertNull(HttpErrors.contextTooLong("exceeds 5"))
    }

    @Test
    fun aPlainTextBodyOfAProxyIsNotLost() {
        assertEquals(ProviderError.BadRequest("nope"), HttpErrors.map(400, "nope", null))
        assertEquals("[1]", HttpErrors.message("[1]"))
        assertEquals("""{"error":"flat"}""", HttpErrors.message("""{"error":"flat"}"""))
        assertEquals("""{"error":{"message":5}}""", HttpErrors.message("""{"error":{"message":5}}"""))
    }

    @Test
    fun aKeyThatCannotBeAHeaderIsACredentialProblem() {
        assertEquals("Bearer sk-test", Credentials.bearer("sk-test").value)
        assertEquals("sk-test", Credentials.apiKey("sk-test").value)
        for (bad in listOf("a\nb", "", "ключ")) {
            assertEquals(ProviderError.Auth, assertFailsWith<ProviderException> { Credentials.bearer(bad) }.error)
            assertEquals(ProviderError.Auth, assertFailsWith<ProviderException> { Credentials.apiKey(bad) }.error)
        }
    }

    @Test
    fun aCredentialHeaderNeverPrintsItsValue() {
        val header = Credentials.bearer("sk-test")

        assertEquals("authorization: «redacted»", header.toString())
        assertEquals("accept: text/event-stream", Header("accept", "text/event-stream").toString())
    }

    @Test
    fun theEnvironmentWinsOverTheKeyring() {
        val credentials =
            Credentials(
                environment = { name -> "sk-env".takeIf { name == "COX_TEST_KEY" } },
                keyring = { error("the keyring must not be asked when the variable is set") },
            )

        assertEquals("sk-env", credentials.resolve("COX_TEST_KEY", "test-section"))
    }

    @Test
    fun theKeyringEntryOfTheSectionIsTheFallback() {
        val asked = mutableListOf<String>()
        val credentials =
            Credentials(
                environment = { "  " },
                keyring = { section ->
                    asked += section
                    "sk-from-keyring"
                },
            )

        assertEquals("sk-from-keyring", credentials.resolve("COX_TEST_KEY", "test-section"))
        assertEquals("sk-from-keyring", credentials.find("", "test-section"))
        assertEquals(listOf("test-section", "test-section"), asked)
    }

    @Test
    fun noKeyAnywhereIsAnAuthErrorOrNothing() {
        val failure = assertFailsWith<ProviderException> { Credentials.NONE.resolve("COX_TEST_KEY", "test-section") }

        assertEquals(ProviderError.Auth, failure.error)
        assertNull(Credentials.NONE.find("COX_TEST_KEY", "test-section"))
    }
}
