package cox.sanitize

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

class RedactTest {
    @Test
    fun redactTable() {
        // The block's trailing newline stays, like every other pattern's tail.
        val pem = "-----BEGIN RSA PRIVATE KEY-----\nMIIEow\n-----END RSA PRIVATE KEY-----"
        val cases =
            listOf(
                "sk-abc12345678" to REDACTED,
                "Bearer tokensecret" to REDACTED,
                "AKIA0123456789ABCDEF" to REDACTED,
                "ghp_0123456789abcdef0123" to REDACTED,
                pem to REDACTED,
                // Both shapes in one line, non-ASCII preserved.
                "key=sk-abcdefghijk Authorization: Bearer tokensecret" to
                    "key=\u00ABredacted\u00BB Authorization: \u00ABredacted\u00BB",
                "caf\u00E9 sk-abcdefghijk \u65E5\u672C\u8A9E" to "caf\u00E9 \u00ABredacted\u00BB \u65E5\u672C\u8A9E",
                // Below the length floors, and ordinary text, stay verbatim.
                "sk-shrt" to "sk-shrt",
                "AKIA0123" to "AKIA0123",
                "plain text 1234" to "plain text 1234",
            )
        for ((input, want) in cases) {
            assertEquals(want, scrub(input), input)
        }
        val clean = "plain text 1234"
        assertSame(clean, scrub(clean))
    }

    @Test
    fun scrubRedactsAnAnthropicKeyWhole() {
        val line = "x-api-key: sk-ant-api03-R2D2_c3po-XyZ0123456789-abcDEF_ghiAA end"
        assertEquals("x-api-key: \u00ABredacted\u00BB end", scrub(line))
    }

    @Test
    fun scrubStopsABearerTokenAtUnicodeWhitespace() {
        assertEquals("\u00ABredacted\u00BB\u0085after", scrub("Bearer tok\u0085after"))
        assertEquals("\u00ABredacted\u00BB\u00A0after", scrub("Bearer tok\u00A0after"))
        assertEquals("\u00ABredacted\u00BB\nnext", scrub("Bearer tok\nnext"))
    }

    @Test
    fun scrubKeepsTheTailOfAPemBlockLineAndUnterminatedBlocksGoWhole() {
        val closed = "a\n-----BEGIN KEY-----\nxx\n-----END KEY-----\nafter"
        assertEquals("a\n\u00ABredacted\u00BB\nafter", scrub(closed))
        assertEquals("a \u00ABredacted\u00BB", scrub("a -----BEGIN KEY-----\nxx\nyy"))
    }

    @Test
    fun scrubRedactsSeveralSecretsAndKeepsSurrogatePairsIntact() {
        val emoji = "\uD83D\uDC69"
        assertEquals(
            "$emoji \u00ABredacted\u00BB $emoji \u00ABredacted\u00BB",
            scrub("$emoji ghp_0123456789abcdef $emoji AKIA0123456789ABCDEF"),
        )
    }

    @Test
    fun scrubLeavesWordsThatOnlyContainAKeyPrefix() {
        // `sk-`, `AKIA` and `ghp_` inside a word are not the start of a key: package names, CSS and prose stay.
        val prose = "pip install flask-sqlalchemy; run the task-scheduler and mask-position; xAKIA0123456789ABCDEF"
        assertSame(prose, scrub(prose))
        assertEquals("ughp_0123456789abcdef", scrub("ughp_0123456789abcdef"))
        // After punctuation, a quote or a separator, a key is still a key.
        assertEquals("(\u00ABredacted\u00BB)", scrub("(sk-abcdefghijk)"))
        assertEquals("\"\u00ABredacted\u00BB\"", scrub("\"sk-proj-abcdefghijk\""))
        assertEquals("token:\u00ABredacted\u00BB", scrub("token:ghp_0123456789abcdef"))
        assertEquals("-\u00ABredacted\u00BB", scrub("-AKIA0123456789ABCDEF"))
        // A PEM block is redacted wherever it starts.
        assertEquals("key\u00ABredacted\u00BB", scrub("key-----BEGIN KEY-----\nxx"))
    }

    @Test
    fun scrubMatchesTheBodyBoundaryExactly() {
        // A key body ends at the first character outside its class; the rest is ordinary text.
        assertEquals("\u00ABredacted\u00BB.tail", scrub("sk-abcdefgh_-9.tail"))
        assertEquals("\u00ABredacted\u00BB!", scrub("ghp_abcdefgh!"))
        assertEquals("ghp_abcdefg!", scrub("ghp_abcdefg!"))
        assertEquals("AKIA0123456789ABCDE-", scrub("AKIA0123456789ABCDE-"))
    }
}
