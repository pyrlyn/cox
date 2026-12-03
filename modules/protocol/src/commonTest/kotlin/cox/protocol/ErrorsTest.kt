package cox.protocol

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals

class ErrorsTest {
    @Test
    fun providerErrorJsonRoundTrip() {
        val error = ProviderError.RateLimited(retryAfter = 30)
        val json = CoxJson.encodeToString(ProviderError.serializer(), error)
        assertEquals("""{"type":"rate_limited","retry_after":30}""", json)
        assertEquals(error, CoxJson.decodeFromString(ProviderError.serializer(), json))
    }

    @Test
    fun aMissingRetryAfterReadsAsNone() {
        val error = CoxJson.decodeFromString(ProviderError.serializer(), """{"type":"rate_limited"}""")
        assertEquals(ProviderError.RateLimited(null), error)
    }

    @Test
    fun coreErrorWrapsProviderAndToolErrors() {
        val errors =
            listOf(
                CoreError.Tool(CallId.new(), ToolError.Timeout),
                CoreError.Provider(ProviderError.ContextTooLong(max = 10, got = 20)),
                CoreError.Store(StoreError.Corrupt("/a/cox.db")),
                CoreError.Budget(1.5, 10.0),
            )
        for (error in errors) {
            val json = CoxJson.encodeToString(CoreError.serializer(), error)
            assertEquals(error, CoxJson.decodeFromString(CoreError.serializer(), json))
        }
    }

    @Test
    fun errorTagsAreSnakeCase() {
        val json = CoxJson.encodeToString(ToolError.serializer(), ToolError.RootsMismatch(listOf("a"), listOf("b")))
        assertEquals(
            "roots_mismatch",
            Json
                .parseToJsonElement(json)
                .jsonObject
                .getValue("type")
                .jsonPrimitive.content,
        )
        val tag = CoxJson.encodeToString(CoreError.serializer(), CoreError.ExternalAgentRefused("a", "m"))
        assertEquals("""{"type":"external_agent_refused","agent":"a","message":"m"}""", tag)
    }

    @Test
    fun describeMatchesTheDisplayText() {
        assertEquals("provider auth failed", ProviderError.Auth.describe())
        assertEquals("rate limited", ProviderError.RateLimited(null).describe())
        assertEquals("rate limited, retry after 30s", ProviderError.RateLimited(30).describe())
        assertEquals("context too long: 20 tokens > 10 max", ProviderError.ContextTooLong(10, 20).describe())
        assertEquals("parse error at line 7", ProviderError.Parse(7).describe())
        assertEquals("ambiguous match: 2 candidates", ToolError.Ambiguous(listOf("1", "2")).describe())
        assertEquals("too large: 9 bytes > 5 cap", ToolError.TooLarge(9, 5).describe())
        assertEquals("path \"/a\" escapes workspace root \"/r\"", ToolError.Confined("/a", "/r").describe())
        assertEquals(
            "snapshot roots differ: before [\"a\", \"b\"], after []",
            ToolError.RootsMismatch(listOf("a", "b"), emptyList()).describe(),
        )
        assertEquals("migration failed: 1 -> 2", StoreError.Migrate(1, 2).describe())
    }

    @Test
    fun describeNestsAndFormatsMoney() {
        assertEquals("budget exceeded: spent \$1.50 of \$10.00", CoreError.Budget(1.5, 10.0).describe())
        assertEquals("budget exceeded: spent \$0.07 of \$3.00", CoreError.Budget(0.07, 3.0).describe())
        assertEquals("provider error: provider overloaded", CoreError.Provider(ProviderError.Overloaded).describe())
        val call = CallId(FIXED_ULID)
        assertEquals("tool call $FIXED_ULID failed: not found", CoreError.Tool(call, ToolError.NotFound).describe())
        assertEquals("store error: io error", CoreError.Store(StoreError.Io).describe())
        assertEquals("hook h error: boom", CoreError.Hook("h", "boom").describe())
        assertEquals("config error at a.b: bad", CoreError.Config("a.b", "bad").describe())
        assertEquals("external agent x failed: m", CoreError.ExternalAgentRefused("x", "m").describe())
    }

    @Test
    fun schemaNewerExplainsTheFix() {
        val text = StoreError.SchemaNewer("0042", "0040").describe()
        assertEquals(
            "cox.db was migrated by a newer cox (schema 0042; this cox knows up to 0040): " +
                "update this cox (e.g. `brew upgrade cox`, or the app's own update) or run the newer one",
            text,
        )
    }
}
