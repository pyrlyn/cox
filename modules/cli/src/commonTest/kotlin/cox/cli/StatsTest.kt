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
        vararg arguments: String,
    ): Pair<Int, RecordingConsole> {
        val console = RecordingConsole()
        return runCli(listOf("stats") + arguments, console) { home } to console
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
            val (exit, console) = stats(home, "--csv")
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
            val (exit, console) = stats(home, "--session", session.value)
            assertEquals(EXIT_OK, exit, "${console.err}")
            val tools = console.out.dropWhile { it != "top tools by archived bytes:" }.drop(1)
            assertEquals(listOf("bash", "read"), tools.map { it.trim().substringBefore(" ") })

            val (_, json) = stats(home, "--session", session.value, "--json")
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
            for (arguments in listOf(arrayOf(), arrayOf("--day"), arrayOf("--project"))) {
                val (exit, console) = stats(home, *arguments)
                assertEquals(EXIT_OK, exit)
                assertEquals(listOf("No usage records found"), console.out)
            }
            val (_, console) = stats(home, "--session", SessionId.new().value)
            assertEquals(listOf("No usage records found for this session"), console.out)
        }

    @Test
    fun conflictingFlagsAreAUsageErrorThatNeverOpensTheStore() {
        val id = SessionId.new().value
        val cases =
            mapOf(
                listOf("--json", "--csv") to "--json and --csv are mutually exclusive",
                listOf("--session", id, "--day") to "--session cannot be combined with --day, --month or --project",
                listOf("--session", "x") to "invalid session id 'x'",
                listOf("--project", "--cache") to "--project cannot be combined with --day, --month or --cache",
                listOf("--cache") to "--cache needs --session",
                listOf("--session") to "--session needs a value",
                listOf("--weekly") to "unexpected argument '--weekly'",
            )
        for ((arguments, message) in cases) {
            val console = RecordingConsole()
            val exit =
                runBlockingTest { runCli(listOf("stats") + arguments, console) { error("the store was opened") } }
            assertEquals(EXIT_USAGE, exit, "$arguments")
            assertEquals(listOf("cox: $message", "Try 'cox --help'."), console.err, "$arguments")
        }
    }

    @Test
    fun valuesGoInlineOrAsTheNextWord() {
        val id = SessionId.new()
        assertEquals(StatsArgs(session = id), StatsArgs.parse(listOf("--session=$id")).getOrThrow())
        assertEquals(
            StatsArgs(byProject = true, project = "cox"),
            StatsArgs.parse(listOf("--project", "cox")).getOrThrow(),
        )
        // A flag after --project is the next flag, not the project's name.
        assertEquals(
            StatsArgs(byProject = true, json = true),
            StatsArgs.parse(listOf("--project", "--json")).getOrThrow(),
        )
    }

    private companion object {
        const val OUTPUT = 10
        const val CACHE_READ = 90
        const val LATENCY = 100L
        const val EFFORT_COLUMN = 4
        const val SMALL_OUTPUT = 5
        const val LARGE_OUTPUT = 100
        const val COST_TOLERANCE = 1e-9
    }
}
