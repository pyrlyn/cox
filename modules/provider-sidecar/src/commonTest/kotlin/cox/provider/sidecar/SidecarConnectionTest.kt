package cox.provider.sidecar

import cox.protocol.ProviderError
import cox.protocol.ProviderEvent
import cox.protocol.ProviderException
import cox.protocol.ProviderSection
import cox.protocol.StopReason
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private val OPEN = OpenParams(SidecarWire.ANTHROPIC, ProviderSection(model = "m"), apiKey = "sk-test")

class SidecarConnectionTest {
    @Test
    fun aCallsEventsArriveInOrderBeforeItEnds() =
        runTest {
            val sidecar =
                ScriptedSidecar(backgroundScope) {
                    send(ProviderEvent.TextDelta("a"))
                    send(ProviderEvent.TextDelta("b"))
                    send(ProviderEvent.Stop(StopReason.EndTurn))
                    StreamResult()
                }
            val events = SidecarConnection(sidecar, backgroundScope).stream(OPEN, sampleRequest()).toList()
            val expected =
                listOf(
                    ProviderEvent.TextDelta("a"),
                    ProviderEvent.TextDelta("b"),
                    ProviderEvent.Stop(StopReason.EndTurn),
                )
            assertEquals(expected, events)
            assertEquals(sampleRequest(), sidecar.streamed.single().request)
        }

    @Test
    fun theFailureTheSidecarAnswersIsTheCallsFailure() =
        runTest {
            val sidecar = ScriptedSidecar(backgroundScope) { StreamResult(ProviderError.BadRequest("nope")) }
            val failure =
                assertFailsWith<ProviderException> {
                    SidecarConnection(sidecar, backgroundScope).stream(OPEN, sampleRequest()).toList()
                }
            assertEquals(ProviderError.BadRequest("nope"), failure.error)
        }

    @Test
    fun aSectionIsOpenedOncePerSidecarWithItsKey() =
        runTest {
            val sidecar = ScriptedSidecar(backgroundScope) { StreamResult() }
            val connection = SidecarConnection(sidecar, backgroundScope)
            val other = OPEN.copy(section = ProviderSection(model = "n"))
            connection.stream(OPEN, sampleRequest()).toList()
            connection.stream(OPEN, sampleRequest()).toList()
            connection.stream(other, sampleRequest()).toList()
            assertEquals(listOf(OPEN, other), sidecar.opened)
            assertEquals(listOf("h1", "h1", "h2"), sidecar.streamed.map { it.handle })
            assertEquals("sk-test", sidecar.opened.first().apiKey)
            assertEquals(1, sidecar.launches)
        }

    @Test
    fun aCrashFailsTheCallAsTheNetworkWouldAndTheNextCallStartsANewSidecar() =
        runTest {
            val sidecar = ScriptedSidecar(backgroundScope) { if (launch == 1) crash() else StreamResult() }
            val connection = SidecarConnection(sidecar, backgroundScope)
            val failure = assertFailsWith<ProviderException> { connection.stream(OPEN, sampleRequest()).toList() }
            assertEquals(ProviderError.Network, failure.error)
            assertEquals(emptyList(), connection.stream(OPEN, sampleRequest()).toList())
            assertEquals(2, sidecar.launches)
            assertEquals(2, sidecar.opened.size)
        }

    @Test
    fun cancellingTheCollectorWithdrawsTheCallFromTheSidecar() =
        runTest {
            val withdrawn = CompletableDeferred<Unit>()
            val sidecar =
                ScriptedSidecar(backgroundScope) {
                    send(ProviderEvent.TextDelta("a"))
                    try {
                        awaitCancellation()
                    } finally {
                        withdrawn.complete(Unit)
                    }
                }
            val first = SidecarConnection(sidecar, backgroundScope).stream(OPEN, sampleRequest()).first()
            assertEquals(ProviderEvent.TextDelta("a"), first)
            withdrawn.await()
            assertTrue(withdrawn.isCompleted)
        }

    @Test
    fun aSidecarOfAnotherProtocolIsRefused() =
        runTest {
            val sidecar = ScriptedSidecar(backgroundScope, protocol = SidecarProtocol.VERSION + 1) { StreamResult() }
            val failure =
                assertFailsWith<ProviderException> {
                    SidecarConnection(sidecar, backgroundScope).stream(OPEN, sampleRequest()).toList()
                }
            assertTrue(failure.error is ProviderError.BadRequest)
            assertTrue(sidecar.opened.isEmpty())
        }

    @Test
    fun theKeyNeverPrints() {
        assertFalse("sk-test" in OPEN.toString())
        assertTrue("***" in OPEN.toString())
    }
}
