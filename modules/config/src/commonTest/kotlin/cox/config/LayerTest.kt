package cox.config

import cox.protocol.Config
import cox.protocol.Providers
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private fun tree(json: String): JsonObject = Json.parseToJsonElement(json).jsonObject

/** The layering on trees, which runs the same on every target; the file-based archive tests are in nativeTest. */
class LayerTest {
    @Test
    fun theDefaultsDecodeAndMatchTheProtocolsOwnDefaults() {
        val loaded = loadConfig(ConfigSources())
        val config = loaded.config
        assertEquals("claude-sonnet-5", config.tiers.code.model)
        assertTrue("deepseek" in config.providers.sections)
        assertTrue(config.providers.modelsFor("anthropic").isNotEmpty())
        // The protocol documents its defaults as the shipped config's; this keeps the two from drifting apart.
        assertEquals(Config(), config.copy(providers = Providers()))
        assertTrue(loaded.violations.isEmpty())
    }

    @Test
    fun theSchemaFillsKeysTheDefaultFileDoesNotList() {
        // `mcp.enabled` and `hooks.enabled` are not in `default.toml`; the archive's types defaulted them to true.
        assertEquals(JsonPrimitive(true), defaultTree.at(dotted("mcp.enabled")))
        assertEquals(JsonPrimitive(true), defaultTree.at(dotted("hooks.enabled")))
    }

    @Test
    fun envKeyResolvesKnownKeysAndSplitsTheRest() {
        assertEquals("hooks.timeout_s", envKey(defaultTree, "hooks_timeout_s"))
        assertEquals("tiers.code.model", envKey(defaultTree, "tiers_code_model"))
        assertEquals("tui.icons.tool.icon", envKey(defaultTree, "tui_icons_tool_icon"))
        assertEquals("tiers.fast.model", envKey(defaultTree, "tiers_fast_model"))
    }

    @Test
    fun theEnvironmentOverridesKeysWithUnderscores() {
        val loaded =
            loadConfig(
                ConfigSources(
                    environment =
                        mapOf(
                            "COX_TUI_SHOW_THINKING" to "full",
                            "COX_TIERS_CODE_MAX_TOKENS" to "1234",
                        ),
                ),
            )
        assertEquals(JsonPrimitive("full"), loaded.tree.at(dotted("tui.show_thinking")))
        assertEquals(1234, loaded.config.tiers.code.maxTokens)
        assertEquals(Layer.ENV, loaded.sourceOf("tui.show_thinking"))
    }

    @Test
    fun testOnlyCoxVariablesAreNotConfigKeys() {
        val environment =
            mapOf(
                "COX_HOME" to "/scratch/home",
                "COX_EXPECT_SANDBOX" to "bwrap",
                "COX_PROVIDER" to "scripted",
                "COX_SCENARIO" to "/tmp/scenario.toml",
                "COX_PLAIN" to "1",
                "COX_AX_STARTUP_QUIET_MS" to "300",
                "COX_KEYRING" to "off",
                "COX_CURSOR_CLOUD_URL" to "http://127.0.0.1:9",
            )
        val loaded = loadConfig(ConfigSources(environment = environment))
        // COX_HOME still sets `core.home`; nothing else leaked in.
        assertEquals(defaultTree.with(dotted("core.home"), JsonPrimitive("/scratch/home")), loaded.tree)
    }

    @Test
    fun aBadValueNamesItsKey() {
        val cases =
            mapOf(
                """{"tui":{"status_line":{"timeout_ms":99}}}""" to "out of range 100..=10000",
                """{"core":{"max_turns":"many"}}""" to "invalid type",
                """{"core":{"typo":1}}""" to "unknown field `typo`",
                """{"permissions":{"mode":"wide"}}""" to "unknown variant `wide`",
            )
        cases.forEach { (user, why) ->
            val failure = assertFailsWith<ConfigException>(user) { loadConfig(ConfigSources(user = tree(user))) }
            assertTrue(why in failure.error.message, "$user: ${failure.error}")
        }
        val failure =
            assertFailsWith<ConfigException> { loadConfig(ConfigSources(user = tree("""{"core":{"typo":1}}"""))) }
        assertEquals("core.typo", failure.error.key)
    }

    @Test
    fun theClaudeImportAddsRulesAndChangesNoChosenValue() {
        val claude = tree("""{"permissions":{"allow":["Read"],"mode":"bypass"}}""")
        val loaded =
            loadConfig(
                ConfigSources(
                    user = tree("""{"permissions":{"allow":["Bash(ls)"]}}"""),
                    claude = { ClaudeLayers(user = claude) },
                ),
            )
        assertEquals(listOf("Bash(ls)", "Read"), loaded.config.permissions.allow)
        assertEquals("default", (loaded.tree.at(dotted("permissions.mode")) as JsonPrimitive).content)
        val off =
            loadConfig(
                ConfigSources(
                    user = tree("""{"permissions":{"import_claude_settings":false}}"""),
                    claude = { error("the import is off, so the layer is never read") },
                ),
            )
        assertFalse(off.config.permissions.importClaudeSettings)
    }

    @Test
    fun everyGuardedKeyHasItsOwnReason() {
        LoadedConfig.GUARDED_KEYS.forEach { key ->
            assertTrue(GuardViolation(key, "", "").reason != GuardViolation.GUARD_REASON, key)
        }
    }

    @Test
    fun mergeReplacesArraysAndAdjoinConcatenatesThem() {
        val base = tree("""{"a":{"list":[1],"x":1}}""")
        val over = tree("""{"a":{"list":[2],"x":2,"y":3}}""")
        assertEquals(tree("""{"a":{"list":[2],"x":2,"y":3}}"""), merge(base, over))
        assertEquals(tree("""{"a":{"list":[1,2],"x":1,"y":3}}"""), adjoin(base, over))
    }

    @Test
    fun nonFiniteBudgetValuesAreRejectedBySchemaAndGuard() {
        val nanProject =
            JsonObject(
                mapOf(
                    "budget" to JsonObject(mapOf("session_usd" to JsonPrimitive(Double.NaN))),
                ),
            )
        assertFailsWith<ConfigException> {
            loadConfig(ConfigSources(project = nanProject))
        }
        val infProject =
            JsonObject(
                mapOf(
                    "budget" to JsonObject(mapOf("monthly_usd" to JsonPrimitive(Double.POSITIVE_INFINITY))),
                ),
            )
        assertFailsWith<ConfigException> {
            loadConfig(ConfigSources(project = infProject))
        }
        val (_, violations) = applyProjectGuards(merge(defaultTree, nanProject), defaultTree) { false }
        assertTrue(violations.any { it.key == "budget.session_usd" })
    }
}
