package cox.cli

import cox.protocol.ArchivePut
import cox.protocol.CallId
import cox.protocol.Effort
import cox.protocol.Job
import cox.protocol.ModelId
import cox.protocol.ProviderId
import cox.protocol.SessionId
import cox.protocol.Tier
import cox.protocol.Usage
import cox.protocol.UsageRow
import cox.store.testkit.sessionRow
import cox.store.testkit.withHome
import cox.store.testkit.withStore
import kotlinx.io.files.Path
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class StatsTest {
    private fun row(
        job: Job,
        tier: Tier,
        turn: Int,
        input: Int,
        cost: Double,
    ) = UsageRow(
        SessionId.new(),
        turn,
        job,
        tier,
        ProviderId.Anthropic,
        ModelId("claude-sonnet-5"),
        effort = Effort.HIGH,
        usage = Usage(input, OUTPUT, CACHE_READ, 0, estimated = false, costUsd = cost, latencyMs = LATENCY),
    )

    private suspend fun stats(
        home: Path,
        args: StatsArgs = StatsArgs(),
    ): Pair<Int, RecordingConsole> {
        val console = RecordingConsole()
        return runStats(args, console) { home } to console
    }

    /** Ported from `stats_session_summary_groups_by_tier_and_job`. */
    @Test
    fun theSessionSummaryGroupsByTierAndJob() {
        val rows =
            listOf(
                row(Job.Main, Tier.CODE, 1, 100, 0.01),
                row(Job.Main, Tier.CODE, 2, 200, 0.02),
                row(Job.Compact, Tier.CHEAP, 3, 50, 0.001),
            )
        val summary = summarize(SessionId.new(), rows)
        assertEquals(3, summary.turns)
        assertEquals(listOf("cheap" to "compact", "code" to "main"), summary.byTierJob.map { it.tier to it.job })
        assertEquals(2, summary.byTierJob.single { it.job == "main" }.calls)
        // The context of a call is its input plus the cache it read and wrote: (100+90) + (200+90) + (50+90).
        assertEquals(190L + 290 + 140, summary.contextTokenTurns)
        assertEquals(0.031, summary.costUsd, COST_TOLERANCE)
    }

    /** Ported from `stats_json_holds_the_summary_shape`. */
    @Test
    fun theJsonHoldsTheSummaryShape() {
        val summary = summarize(SessionId.new(), listOf(row(Job.Main, Tier.CODE, 1, 100, 0.01)))
        val value = summaryJson(summary).jsonObject
        assertEquals(1, value.getValue("turns").jsonPrimitive.int)
        assertEquals(190, value.getValue("context_token_turns").jsonPrimitive.int)
        val group = value.getValue("by_tier_job").jsonArray[0].jsonObject
        assertEquals("code", group.getValue("tier").jsonPrimitive.content)
    }

    /** Scripts read the archive's numbers, which serde_json wrote with ryu: `0.0001`, never Kotlin's `1.0E-4`. */
    @Test
    fun costsInTheJsonAreWrittenAsTheArchiveWroteThem() {
        val summary = summarize(SessionId.new(), listOf(row(Job.Main, Tier.CODE, 1, 100, SMALL_COST)))
        val text = PrettyJson.encodeToString(JsonElement.serializer(), summaryJson(summary))
        assertTrue("\"cost_usd\": 0.0001" in text, text)
    }

    /** Ported from `stats_csv_starts_with_a_header_row`. */
    @Test
    fun theCsvStartsWithAHeaderRow() {
        val lines = sessionCsv(listOf(row(Job.Main, Tier.CODE, 1, 100, 0.01)))
        assertEquals("turn,job,tier,model,effort,input,output,cache_read,cache_write,cost_usd,latency_ms", lines[0])
        // The effort column carries the recorded tag, not a guessed default.
        assertEquals("high", lines[1].split(",")[EFFORT_COLUMN])
        assertEquals(2, lines.size)
        assertTrue(periodsCsv(emptyList()).single().startsWith("period,tier,job,calls,"))
        assertEquals("-", effortTag(null))
    }

    /** Ported from `stats_reads_the_cox_home_store_not_the_working_directory`. */
    @Test
    fun statsReadsTheLedgerOfTheHome() =
        withHome { home ->
            val session = SessionId.new()
            withStore(home) { store ->
                store.sessionCreate(sessionRow(session))
                store.usageInsert(row(Job.Main, Tier.CODE, 1, 100, 0.01).copy(session = session))
                store.usageInsert(row(Job.Compact, Tier.CHEAP, 2, 50, 0.001).copy(session = session))
            }
            val (exit, console) = stats(home, StatsArgs(csv = true))
            assertEquals(EXIT_OK, exit, "${console.err}")
            assertEquals(
                listOf(
                    "period,tier,job,calls,input,output,cache_read,cache_write,context,cost_usd",
                    "all,cheap,compact,1,50,10,90,0,140,0.0010",
                    "all,code,main,1,100,10,90,0,190,0.0100",
                ),
                console.out.single().lines(),
            )
        }

    @Test
    fun oneSessionShowsItsCallsAndWhereTheArchivedBytesWent() =
        withHome { home ->
            val session = SessionId.new()
            withStore(home) { store ->
                store.sessionCreate(sessionRow(session))
                store.usageInsert(row(Job.Main, Tier.CODE, 1, 100, 0.01).copy(session = session))
                for ((tool, size) in listOf("read" to SMALL_OUTPUT, "bash" to LARGE_OUTPUT)) {
                    store.put(ArchivePut(session, CallId.new(), tool, subject = null, bytes = ByteArray(size)))
                }
            }
            val (exit, console) = stats(home, StatsArgs(session = session))
            assertEquals(EXIT_OK, exit, "${console.err}")
            val tools = console.out.dropWhile { it != "top tools by archived bytes:" }.drop(1)
            assertEquals(listOf("bash", "read"), tools.map { it.trim().substringBefore(" ") })

            val (_, json) = stats(home, StatsArgs(session = session, json = true))
            val value = Json.parseToJsonElement(json.out.single()).jsonObject
            assertEquals(
                session.value,
                value
                    .getValue("session")
                    .jsonObject
                    .getValue("session")
                    .jsonPrimitive.content,
            )
        }

    @Test
    fun anEmptyLedgerSaysSo() =
        withHome { home ->
            for (args in listOf(StatsArgs(), StatsArgs(day = true), StatsArgs(byProject = true))) {
                val (exit, console) = stats(home, args)
                assertEquals(EXIT_OK, exit)
                assertEquals(listOf("No usage records found"), console.out)
            }
            val (_, console) = stats(home, StatsArgs(session = SessionId.new()))
            assertEquals(listOf("No usage records found for this session"), console.out)
        }

    @Test
    fun conflictingFlagsFailBeforeTheStoreIsOpened() {
        val id = SessionId.new()
        val cases =
            mapOf(
                StatsArgs(json = true, csv = true) to "--json and --csv are mutually exclusive",
                StatsArgs(session = id, day = true) to "--session cannot be combined with --day, --month or --project",
                StatsArgs(byProject = true, cache = true) to
                    "--project cannot be combined with --day, --month or --cache",
                StatsArgs(cache = true) to "--cache needs --session",
            )
        for ((args, message) in cases) {
            val console = RecordingConsole()
            val exit = runBlockingTest { runStats(args, console) { error("the store was opened") } }
            assertEquals(EXIT_FAILURE, exit, "$args")
            assertEquals(listOf("Error: $message"), console.err, "$args")
        }
    }

    private companion object {
        const val OUTPUT = 10
        const val CACHE_READ = 90
        const val LATENCY = 100L
        const val EFFORT_COLUMN = 4
        const val SMALL_OUTPUT = 5
        const val LARGE_OUTPUT = 100
        const val COST_TOLERANCE = 1e-9
        const val SMALL_COST = 0.0001
    }
}
