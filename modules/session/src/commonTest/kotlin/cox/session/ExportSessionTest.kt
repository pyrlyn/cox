package cox.session

import cox.protocol.Config
import cox.protocol.Event
import cox.protocol.StopReason
import cox.protocol.Submission
import cox.protocol.TelemetryConfig
import cox.protocol.Tier
import cox.provider.Credentials
import cox.provider.HttpCall
import cox.provider.HttpReply
import cox.provider.HttpTransport
import cox.provider.testkit.Scenario
import cox.provider.testkit.Scripted
import cox.sandbox.testkit.FakeConfinedFiles
import cox.sandbox.testkit.FakeHost
import cox.sandbox.testkit.FakeTree
import cox.store.testkit.withHome
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.io.files.Path
import kotlin.coroutines.ContinuationInterceptor
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** In the prompt, the answer, a path, a file's text, the headers and the working directory; no span may hold it. */
private const val MARKER = "MARKER-7f3a"
private const val WORK = "/work-$MARKER"
private const val COLLECTOR = "http://collector.test"
private const val HEADERS = "OTEL_EXPORTER_OTLP_HEADERS"

private const val SCENARIO =
    """{"turn":[{"tool_calls":[{"name":"read","input":{"path":"$MARKER.txt"}}]},{"text":"done $MARKER"}]}"""

/** `[telemetry]` through a whole session: what a collector gets, and what a broken one costs. */
class ExportSessionTest {
    private class Collector(
        private val answer: suspend () -> Int = { 200 },
    ) : HttpTransport {
        val calls = mutableListOf<HttpCall>()

        override suspend fun <T> exchange(
            call: HttpCall,
            read: suspend (HttpReply) -> T,
        ): T {
            calls += call
            return read(HttpReply(answer(), emptyMap(), emptyFlow()))
        }
    }

    private class Ran(
        val events: List<Event>,
        val warnings: List<String>,
    )

    private suspend fun run(
        home: Path,
        telemetry: TelemetryConfig,
        collector: Collector,
        environment: Map<String, String> = emptyMap(),
    ): Ran {
        val spec =
            SessionSpec(
                config = Config(telemetry = telemetry),
                places = Places(WORK, home),
                standIns = StandIns(provider = Scripted(Scenario.parse(SCENARIO))),
            )
        // The export runs on the test's own clock, so its limits cost no real time.
        val clock = checkNotNull(currentCoroutineContext()[ContinuationInterceptor])
        val machine =
            Machine(
                http = collector,
                parser = null,
                host = FakeHost.MAC,
                files = FakeConfinedFiles(FakeTree().dir(WORK).file("$WORK/$MARKER.txt", "text $MARKER")),
                shell = null,
                home = HomeParts(telemetry = TelemetryParts(environment, clock)),
            )
        val events = mutableListOf<Event>()
        return coroutineScope {
            val opened = openSession(spec, machine, Credentials({ null }, { null }), this)
            launch { for (event in opened.session.events) events += event }
            opened.session.submit(Submission.UserTurn("prompt $MARKER", emptyList(), confirmThink = false))
            opened.close()
            Ran(events, opened.warnings)
        }
    }

    private fun Ran.finished(): Boolean = events.any { it is Event.TurnDone && it.stop == StopReason.EndTurn }

    @Test
    fun nothingIsSentUnlessTheUserTurnsItOn() =
        withHome { home ->
            val collector = Collector()
            val elsewhere = mapOf("OTEL_EXPORTER_OTLP_ENDPOINT" to COLLECTOR)
            listOf(TelemetryConfig(), TelemetryConfig(endpoint = COLLECTOR)).forEach { config ->
                val ran = run(home, config, collector, elsewhere)
                assertTrue(ran.finished(), "${ran.events}")
                assertEquals(emptyList(), ran.warnings)
            }
            assertEquals(0, collector.calls.size)
        }

    @Test
    fun aTurnReachesTheCollectorWithoutAnyOfItsText() =
        withHome { home ->
            val collector = Collector()
            val on = TelemetryConfig(otel = true, endpoint = COLLECTOR)
            val ran = run(home, on, collector, mapOf(HEADERS to "x-key=$MARKER"))
            assertTrue(ran.finished(), "${ran.events}")
            assertTrue(ran.events.any { it is Event.ToolCallDone && it.result.ok }, "the read worked: ${ran.events}")
            val call = collector.calls.single()
            assertEquals("$COLLECTOR/v1/traces", call.url)
            assertEquals(MARKER, call.headers.single { it.name == "x-key" }.value)
            val body = checkNotNull(call.body)
            listOf("invoke_agent cox", "invoke_agent cox.turn", "chat", "execute_tool", "read", "anthropic").forEach {
                assertContains(body, "\"$it\"")
            }
            assertFalse(MARKER in body, body)
        }

    @Test
    fun aCollectorThatHangsOrFailsChangesNothingInTheSession() =
        withHome { home ->
            val on = TelemetryConfig(otel = true, endpoint = COLLECTOR)
            val kinds = run(home, TelemetryConfig(), Collector()).events.map { it::class }
            listOf(Collector { awaitCancellation() }, Collector { 500 }, Collector { error("engine") }).forEach {
                val ran = run(home, on, it)
                assertEquals(1, it.calls.size)
                assertEquals(kinds, ran.events.map { event -> event::class })
            }
        }

    @Test
    fun anExportThatCannotWorkIsAWarningAndTheSessionRuns() =
        withHome { home ->
            val ran = run(home, TelemetryConfig(otel = true), Collector())
            assertTrue(ran.finished())
            assertContains(ran.warnings.single(), "no endpoint")
        }

    @Test
    fun aProviderSectionTheUserNamedIsNotTold() {
        val tiers = Config().tiers
        val names = spanNames(Config(tiers = tiers.copy(code = tiers.code.copy(provider = MARKER))), emptyList())
        assertEquals("custom", names.provider(Tier.CODE))
        assertEquals("anthropic", names.provider(Tier.CHEAP))
    }
}
