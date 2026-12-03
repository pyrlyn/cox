package cox.protocol

import kotlinx.serialization.SerializationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class IdsTest {
    @Test
    fun anIdRoundTripsThroughItsStringForm() {
        val id = SessionId.new()
        assertEquals(id, SessionId(id.toString()))
    }

    @Test
    fun anIdIsABareJsonString() {
        val id = CallId.new()
        val json = CoxJson.encodeToString(CallId.serializer(), id)
        assertEquals("\"$id\"", json)
        assertEquals(id, CoxJson.decodeFromString(CallId.serializer(), json))
    }

    @Test
    fun aGeneratedIdIsAValidUlid() {
        repeat(50) { assertTrue(Ulid.isValid(TurnId.new().value)) }
        assertEquals(26, ItemId.new().value.length)
    }

    @Test
    fun idsGeneratedLaterSortLater() {
        val first = TaskId.new().value
        val last = TaskId.new().value
        assertTrue(first.take(10) <= last.take(10))
    }

    @Test
    fun anInvalidUlidIsRejected() {
        for (bad in listOf(
            "",
            "short",
            "8ZZZZZZZZZZZZZZZZZZZZZZZZZ",
            "01ARZ3NDEKTSV4RRFFQ69G5FAI",
            "01arz3ndektsv4rrffq69g5fav",
        )) {
            assertFailsWith<IllegalArgumentException>("accepted $bad") { ArchiveId(bad) }
        }
        assertFailsWith<IllegalArgumentException> { CoxJson.decodeFromString(SessionId.serializer(), "\"nope\"") }
    }

    @Test
    fun aModelIdIsAnUnvalidatedString() {
        val model = ModelId("claude-sonnet-5")
        assertEquals("\"claude-sonnet-5\"", CoxJson.encodeToString(ModelId.serializer(), model))
        assertEquals("claude-sonnet-5", model.toString())
    }
}

class EnumsTest {
    @Test
    fun effortMediumSitsBetweenLowAndHighAndRoundTripsByName() {
        val all = listOf(Effort.LOW, Effort.MEDIUM, Effort.HIGH, Effort.XHIGH)
        assertEquals(all, Effort.entries)
        assertTrue(all.zipWithNext().all { (a, b) -> a < b })
        for (effort in all) {
            assertEquals(effort, Effort.parse(effort.wireName))
            assertEquals("\"${effort.wireName}\"", CoxJson.encodeToString(Effort.serializer(), effort))
        }
        assertEquals("medium", Effort.MEDIUM.wireName)
        assertNull(Effort.parse("Medium"))
    }

    @Test
    fun tiersAreOrderedCheapestFirst() {
        assertTrue(Tier.CHEAP < Tier.CODE && Tier.CODE < Tier.THINK)
    }

    @Test
    fun breadthAndLoosenessRankTheirModes() {
        val modes = listOf(PermissionMode.PLAN, PermissionMode.DEFAULT, PermissionMode.AUTO, PermissionMode.BYPASS)
        assertEquals(listOf(0, 1, 2, 3), modes.map { it.breadth() })
        val policies =
            listOf(ApprovalPolicy.NEVER, ApprovalPolicy.UNTRUSTED, ApprovalPolicy.ON_REQUEST, ApprovalPolicy.ON_FAILURE)
        assertEquals(listOf(0, 1, 2, 3), policies.map { it.looseness() })
    }

    @Test
    fun kebabAndSnakeSpellingsMatchSerde() {
        assertEquals("on-failure", ApprovalPolicy.ON_FAILURE.wireName)
        assertEquals(
            "\"context-too-long\"",
            CoxJson.encodeToString(CompactReason.serializer(), CompactReason.CONTEXT_TOO_LONG),
        )
        assertEquals("\"read_only\"", CoxJson.encodeToString(Risk.serializer(), Risk.READ_ONLY))
        assertEquals(
            "\"session_start\"",
            CoxJson.encodeToString(RepoMapReason.serializer(), RepoMapReason.SESSION_START),
        )
    }

    @Test
    fun hookEventsKnowTheirClaudeCodeName() {
        assertEquals("PostToolUseFailure", HookEvent.POST_TOOL_USE_FAILURE.hookName)
        assertEquals(
            "\"post_tool_use_failure\"",
            CoxJson.encodeToString(HookEvent.serializer(), HookEvent.POST_TOOL_USE_FAILURE),
        )
        assertEquals(
            HookEvent.entries.size,
            HookEvent.entries
                .map { it.hookName }
                .toSet()
                .size,
        )
    }

    @Test
    fun usageContextTokensSumsTheCacheFields() {
        assertEquals(100 + 30 + 5, sampleUsage().contextTokens())
        assertEquals(Int.MAX_VALUE, sampleUsage().copy(inputTokens = Int.MAX_VALUE).contextTokens())
    }
}

class JobAndProviderTest {
    private fun job(json: String): Job = CoxJson.decodeFromString(Job.serializer(), json)

    private fun encode(job: Job): String = CoxJson.encodeToString(Job.serializer(), job)

    @Test
    fun jobTagsArePlainStringsAndPluginRoundTripsById() {
        assertEquals("\"main\"", encode(Job.Main))
        assertEquals("\"hook\"", encode(Job.Hook))
        assertEquals("\"plugin:git-glance\"", encode(Job.Plugin("git-glance")))
        assertEquals(Job.Plugin("git-glance"), job("\"plugin:git-glance\""))
        assertEquals(Job.Main, job("\"main\""))
    }

    @Test
    fun everyFixedJobRoundTrips() {
        val jobs =
            listOf(
                Job.Main,
                Job.Plan,
                Job.Compact,
                Job.Title,
                Job.Summarize,
                Job.Commit,
                Job.Memory,
                Job.Explore,
                Job.Shell,
                Job.Agent,
                Job.Hook,
            )
        for (each in jobs) assertEquals(each, job(encode(each)))
    }

    @Test
    fun anEmptyPluginIdAndAnUnknownTagAreErrors() {
        assertFailsWith<SerializationException> { job("\"plugin:\"") }
        assertFailsWith<SerializationException> { job("\"bogus\"") }
    }

    @Test
    fun providerIdsUseTheSameShape() {
        fun provider(json: String): ProviderId = CoxJson.decodeFromString(ProviderId.serializer(), json)
        assertEquals("\"openai\"", CoxJson.encodeToString(ProviderId.serializer(), ProviderId.OpenAi))
        assertEquals(ProviderId.Plugin("abi"), provider("\"plugin:abi\""))
        assertEquals(ProviderId.External, provider("\"external\""))
        assertFailsWith<SerializationException> { provider("\"plugin:\"") }
        assertFailsWith<SerializationException> { provider("\"nope\"") }
    }
}
