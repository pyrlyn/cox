package cox.telemetry

import cox.protocol.ProviderError
import cox.protocol.ProviderException
import cox.protocol.TelemetryConfig
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class SpanExporterTest {
    private val target =
        OtlpSetup
            .of(
                TelemetryConfig(otel = true, endpoint = "http://collector.test"),
                mapOf("OTEL_EXPORTER_OTLP_HEADERS" to "x-key=k"),
            ).target!!

    private fun span(name: String = "s") =
        Span(SpanIds.trace(), SpanIds.span(), null, name, SpanKind.INTERNAL, 1, 2, emptyMap(), failed = false)

    private fun TestScope.exporter(
        collector: FakeCollector,
        limits: ExportLimits = ExportLimits(),
    ) = SpanExporter(target, collector, StandardTestDispatcher(testScheduler), limits).also { it.start() }

    @Test
    fun spansGatherIntoOneRequest() =
        runTest {
            val collector = FakeCollector()
            val exporter = exporter(collector)
            repeat(3) { exporter.offer(span("s$it")) }
            runCurrent()
            assertEquals(0, collector.calls.size, "the first span waits for more")
            advanceTimeBy(6.seconds)
            val call = collector.calls.single()
            assertEquals("http://collector.test/v1/traces", call.url)
            assertEquals(
                listOf("content-type" to "application/json", "x-key" to "k"),
                call.headers.map {
                    it.name to
                        it.value
                },
            )
            assertEquals(listOf("s0", "s1", "s2"), collector.spans().map { it.text("name") })
            val sent =
                Json
                    .parseToJsonElement(call.body!!)
                    .jsonObject
                    .getValue("resourceSpans")
                    .jsonArray
                    .single()
            assertEquals(
                "cox",
                sent.jsonObject
                    .getValue("resource")
                    .jsonObject
                    .attributes()["service.name"],
            )
            exporter.close()
            assertEquals(3, exporter.sent)
        }

    @Test
    fun closingSendsWhatIsQueuedAtOnceInBatches() =
        runTest {
            val collector = FakeCollector()
            val exporter = exporter(collector, ExportLimits(batch = 2))
            repeat(5) { exporter.offer(span()) }
            exporter.close()
            assertEquals(listOf(2, 2, 1), collector.calls.map { spansOf(it.body!!).size })
            assertEquals(0, currentTime, "nothing waited")
        }

    @Test
    fun aFullQueueDropsInsteadOfWaiting() =
        runTest {
            val exporter = exporter(FakeCollector { awaitCancellation() }, ExportLimits(queue = 10))
            exporter.offer(span())
            advanceTimeBy(6.seconds)
            repeat(100) { exporter.offer(span()) }
            assertEquals(90, exporter.dropped)
            exporter.close()
        }

    @Test
    fun aCollectorThatNeverAnswersHoldsTheEndForTheLimitOnly() =
        runTest {
            val exporter = exporter(FakeCollector { awaitCancellation() })
            exporter.offer(span())
            withTimeout(60.seconds) { exporter.close() }
            assertEquals(2.seconds.inWholeMilliseconds, currentTime)
            assertEquals(0, exporter.sent)
        }

    @Test
    fun aBusyCollectorIsTriedAgainAndThenGivenUp() =
        runTest {
            val recovering = FakeCollector { request -> if (request < 3) 503 else 200 }
            val first = exporter(recovering)
            first.offer(span())
            advanceTimeBy(60.seconds)
            assertEquals(3 to 1, recovering.calls.size to first.sent)
            val down = FakeCollector { 503 }
            val second = exporter(down)
            second.offer(span())
            advanceTimeBy(60.seconds)
            assertEquals(3 to 1, down.calls.size to second.lost)
            listOf(first, second).forEach { it.close() }
        }

    @Test
    fun aRefusedRequestIsNotRepeated() =
        runTest {
            val collector = FakeCollector { 400 }
            val exporter = exporter(collector)
            exporter.offer(span())
            advanceTimeBy(60.seconds)
            assertEquals(1 to 1, collector.calls.size to exporter.lost)
            exporter.close()
        }

    @Test
    fun whateverTheEngineThrowsTheNextBatchIsStillSent() =
        runTest {
            val failures =
                listOf(ProviderException(ProviderError.Network), IllegalStateException("engine"), timedOutInside())
            failures.forEach { failure ->
                val collector = FakeCollector { request -> if (request == 1) throw failure else 200 }
                val exporter = exporter(collector, ExportLimits(attempts = 1))
                exporter.offer(span("lost"))
                advanceTimeBy(20.seconds)
                exporter.offer(span("sent"))
                advanceTimeBy(20.seconds)
                assertEquals(1 to 1, exporter.lost to exporter.sent, "$failure")
                exporter.close()
            }
        }

    // A timeout an engine leaks is a cancellation by type; it must not be taken for the exporter's own end.
    private suspend fun timedOutInside(): Exception {
        val failure = runCatching { withTimeout(1.seconds) { awaitCancellation() } }.exceptionOrNull()
        assertTrue(failure is Exception)
        return failure
    }
}
