package cox.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ConfigTest {
    private val config = Config()

    @Test
    fun theDefaultsAreTheShippedOnes() {
        assertEquals(200, config.core.maxTurns)
        assertEquals(4, config.core.parallelTools)
        assertEquals(PermissionMode.DEFAULT, config.permissions.mode)
        assertEquals(ApprovalPolicy.ON_REQUEST, config.permissions.approval)
        assertEquals(5.0, config.budget.sessionUsd)
        assertEquals(0.8, config.budget.warnAt)
        assertTrue(config.budget.cheapCounts)
    }

    @Test
    fun onlyTheThinkTierAsksForConfirmation() {
        assertEquals(listOf(Tier.THINK), Tier.entries.filter { config.tiers[it].confirm })
    }

    @Test
    fun everyTierNamesAModelAndItsOutputCap() {
        assertEquals(
            listOf("claude-haiku-4-5" to 4096, "claude-sonnet-5" to 16_384, "claude-fable-5-1" to 32_768),
            Tier.entries.map { config.tiers[it].model to config.tiers[it].maxTokens },
        )
    }

    @Test
    fun theMainTurnRunsOnCodeAPlanOnThinkAndTheRestOnCheap() {
        assertEquals(Tier.CODE, config.jobs.tierFor(Job.Main))
        assertEquals(Tier.THINK, config.jobs.tierFor(Job.Plan))
        val rest =
            listOf(
                Job.Compact,
                Job.Title,
                Job.Summarize,
                Job.Commit,
                Job.Memory,
                Job.Explore,
                Job.Shell,
                Job.Agent,
                Job.Hook,
                Job.Plugin("acme"),
            )
        assertEquals(setOf(Tier.CHEAP), rest.map { config.jobs.tierFor(it) }.toSet())
    }

    @Test
    fun aSectionThatDoesNotExistListsNoModels() {
        val providers = Providers(mapOf("local" to ProviderSection(models = listOf(ProviderModel("qwen3-coder")))))

        assertEquals(listOf("qwen3-coder"), providers.modelsFor("local").map { it.id })
        assertEquals(emptyList(), providers.modelsFor("nowhere"))
    }
}
