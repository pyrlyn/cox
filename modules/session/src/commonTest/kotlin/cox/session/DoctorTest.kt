package cox.session

import cox.mcp.MemorySecrets
import cox.mcp.StoredCredentials
import cox.protocol.Config
import cox.protocol.McpServerConfig
import cox.protocol.ProviderSection
import cox.protocol.Providers
import cox.provider.Credentials
import cox.sandbox.HostOs
import cox.sandbox.testkit.FakeHost
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private const val NOW = 1_000_000L
private const val LIFETIME_S = 60L

private fun coding(
    provider: String,
    vararg sections: Pair<String, ProviderSection>,
): Config =
    Config().let { base ->
        base.copy(
            tiers = base.tiers.copy(code = base.tiers.code.copy(provider = provider)),
            providers = Providers(sections = sections.toMap()),
        )
    }

/** A lookup that fails the test if it is asked: the real keychain is never read. */
private val NEVER_ASKED = Credentials({ error("no key may be resolved") }, { error("no key may be resolved") })

/** Ported from the archive's `cox-session/src/doctor.rs` tests and the MCP rows of `cox/src/doctor.rs`. */
class DoctorTest {
    @Test
    fun doctorChecksTheKeyTheCodeTierProviderNames() {
        val config = coding(Providers.ANTHROPIC, Providers.ANTHROPIC to ProviderSection(apiKeyEnv = "MY_ANTHROPIC_KEY"))
        val asked = mutableListOf<String>()
        val result =
            checkApiKeys(
                config,
                Credentials({
                    asked += it
                    null
                }, {
                    asked += "cox/$it"
                    null
                }),
            )
        assertEquals(listOf("MY_ANTHROPIC_KEY", "cox/anthropic"), asked)
        assertEquals(CheckResult.FAIL, result.status)
        assertEquals(CheckResult.OK, checkApiKeys(coding(Providers.LOCAL), NEVER_ASKED).status)
        val lmStudio = checkApiKeys(coding(Providers.LMSTUDIO), Credentials({ null }, { null }))
        assertEquals(CheckResult.WARN, lmStudio.status)
        assertTrue("LM_API_TOKEN" in lmStudio.detail, lmStudio.detail)
    }

    @Test
    fun doctorFailsWhenTheCodeTierNamesAnUnknownProvider() {
        val result = checkApiKeys(coding("nosuch"), NEVER_ASKED)
        assertEquals(CheckResult.FAIL, result.status)
        assertTrue("[providers.nosuch]" in result.detail, result.detail)
    }

    @Test
    fun doctorWarnsNotFailsWhenAKeylessSectionHasNoKey() {
        val section = "cox-doctor-test-keyless"
        val config = coding(section, section to ProviderSection(apiKeyEnv = "COX_DOCTOR_TEST_UNSET_KEY"))
        val result = checkApiKeys(config, Credentials({ null }, { null }))
        assertEquals(CheckResult.WARN, result.status)
        assertTrue("-s cox -a $section" in result.fix)
    }

    @Test
    fun theProviderKeyIsFoundInAnInjectedStore() {
        val config = coding(Providers.ANTHROPIC)
        val stored = Credentials({ null }) { section -> "sk-test".takeIf { section == Providers.ANTHROPIC } }
        assertEquals(CheckResult.OK, checkApiKeys(config, stored).status)
        val missing = checkApiKeys(config, Credentials({ null }, { null }))
        assertEquals(CheckResult.FAIL, missing.status)
        assertTrue("cox/anthropic" in missing.detail)
    }

    @Test
    fun theSandboxRowNamesTheBackendOrHowToGetOne() {
        assertEquals(
            CheckResult.ok("sandbox", "seatbelt"),
            checkSandbox(FakeHost(HostOs.MACOS, sandboxExec = true), Config()),
        )
        val none = checkSandbox(FakeHost(HostOs.LINUX), Config())
        assertEquals(CheckResult.WARN, none.status)
        assertTrue("bubblewrap" in none.fix, none.fix)
    }

    @Test
    fun theMcpSandboxRowNamesEveryOptedOutStdioServer() {
        val servers =
            mapOf(
                "b" to McpServerConfig(command = "x", sandbox = false),
                "a" to McpServerConfig(command = "y", sandbox = false),
                "web" to McpServerConfig(url = "https://example.invalid", sandbox = false),
                "kept" to McpServerConfig(command = "z"),
            )
        assertEquals("unsandboxed by config: a, b", checkMcpSandbox(servers).detail)
        assertEquals(CheckResult.OK, checkMcpSandbox(emptyMap()).status)
    }

    @Test
    fun theMcpAuthRowWarnsOnlyOnAnExpiredToken() =
        runTest {
            val secrets = MemorySecrets()
            assertEquals(CheckResult.ok("mcp auth web", "none"), checkMcpAuth("web", secrets, NOW))
            val token =
                buildJsonObject {
                    put("access_token", JsonPrimitive("t"))
                    put("expires_in", JsonPrimitive(LIFETIME_S))
                }
            secrets.store("web").save(StoredCredentials("c", token, tokenReceivedAt = NOW - LIFETIME_S - 1))
            val expired = checkMcpAuth("web", secrets, NOW)
            assertEquals(CheckResult.warn("mcp auth web", "expired", "run `cox mcp login web`"), expired)
        }
}
