package cox.pluginhost

import cox.pluginapi.InitIn
import cox.pluginapi.InitOut
import cox.pluginapi.SessionInfo
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class PluginHostTest {
    private val input = "{}".encodeToByteArray()

    /** A plugin whose `block` export waits for [gate]; [order] lists the exports in the order the worker ran them. */
    private class Gated {
        val gate = CompletableDeferred<Unit>()
        val started = CompletableDeferred<Unit>()
        val order = ArrayList<String>()
        val instance =
            FakeInstance(setOf("block", "control", "event")) { export, input, _ ->
                if (export == "block") {
                    started.complete(Unit)
                    runBlocking { gate.await() }
                }
                order += export
                input
            }
    }

    /** Ported from `stop_flags_is_stopped_without_closing_the_worker`: `stop` marks liveness and closes nothing. */
    @Test
    fun stopFlagsIsStoppedAndTheWorkerStillServes() =
        runBlocking<Unit> {
            PluginHost("t", FakeInstance(setOf("echo")), 1.seconds).use { host ->
                assertFalse(host.isStopped())
                host.stop()
                host.stop()
                assertTrue(host.isStopped())

                assertContentEquals(input, host.call(Lane.CONTROL, "echo", input, 1.seconds))
            }
        }

    @Test
    fun controlCallsAreServedBeforeEvents() =
        runBlocking<Unit> {
            val plugin = Gated()
            PluginHost("t", plugin.instance, 1.seconds).use { host ->
                val blocked = async { host.call(Lane.CONTROL, "block", input, 1.seconds) }
                plugin.started.await()
                val event =
                    async(start = CoroutineStart.UNDISPATCHED) { host.call(Lane.EVENT, "event", input, 1.seconds) }
                val control =
                    async(start = CoroutineStart.UNDISPATCHED) { host.call(Lane.CONTROL, "control", input, 1.seconds) }

                plugin.gate.complete(Unit)
                listOf(blocked, event, control).awaitAll()

                assertEquals(listOf("block", "control", "event"), plugin.order)
            }
        }

    @Test
    fun aFullLaneIsBusy() =
        runBlocking<Unit> {
            val plugin = Gated()
            PluginHost("t", plugin.instance, 1.seconds).use { host ->
                val blocked = async { host.call(Lane.CONTROL, "block", input, 1.seconds) }
                plugin.started.await()
                val queued =
                    List(PluginHost.CONTROL_DEPTH) {
                        async(
                            start = CoroutineStart.UNDISPATCHED,
                        ) { host.call(Lane.CONTROL, "control", input, 1.seconds) }
                    }

                assertFailsWith<PluginError.Busy> { host.call(Lane.CONTROL, "control", input, 1.seconds) }
                val event =
                    async(start = CoroutineStart.UNDISPATCHED) { host.call(Lane.EVENT, "event", input, 1.seconds) }
                plugin.gate.complete(Unit)

                (queued + blocked + event).awaitAll()
                assertEquals(PluginHost.CONTROL_DEPTH + 2, plugin.order.size, "the other lane still had room")
            }
        }

    @Test
    fun aClosedHostStopsQueuedAndLaterCalls() =
        runBlocking<Unit> {
            val plugin = Gated()
            val host = PluginHost("t", plugin.instance, 1.seconds)
            val blocked = async { host.call(Lane.CONTROL, "block", input, 1.seconds) }
            plugin.started.await()
            // Caught inside, so its failure does not cancel the test's scope.
            val queued =
                async(start = CoroutineStart.UNDISPATCHED) {
                    runCatching { host.call(Lane.EVENT, "event", input, 1.seconds) }.exceptionOrNull()
                }

            host.close()

            assertIs<PluginError.Stopped>(queued.await(), "close does not wait for the running call")
            plugin.gate.complete(Unit)
            assertContentEquals(input, blocked.await(), "the running call still answers")
            assertFailsWith<PluginError.Stopped> { host.call(Lane.CONTROL, "control", input, 1.seconds) }
        }

    @Test
    fun theDeadlineIsCutToTheCallCapAndChargedAsGas() =
        runBlocking<Unit> {
            val gas = ArrayList<Long>()
            val instance = FakeInstance(setOf("cox_render")) { _, input, budget -> input.also { gas += budget } }
            PluginHost("t", instance, 200.milliseconds).use { host ->
                host.call(Lane.CONTROL, "cox_render", input, Deadlines.RENDER)
                host.call(Lane.CONTROL, "cox_render", input, Deadlines.COMMAND)
            }

            assertEquals(listOf(40_000_000L, 400_000_000L), gas)
        }

    @Test
    fun aFailedCallReachesItsCallerAndTheWorkerGoesOn() =
        runBlocking<Unit> {
            val instance =
                FakeInstance(setOf("boom", "fine")) { export, input, _ ->
                    if (export == "boom") throw PluginError.Trap(export, "unreachable") else input
                }
            PluginHost("t", instance, 1.seconds).use { host ->
                val failure = assertFailsWith<PluginError.Trap> { host.call(Lane.CONTROL, "boom", input, 1.seconds) }

                assertEquals("plugin call `boom` failed: unreachable", failure.message)
                assertContentEquals(input, host.call(Lane.CONTROL, "fine", input, 1.seconds))
                assertNull(host.call(Lane.CONTROL, "cox_render", input, 1.seconds), "an absent export is no answer")
            }
        }

    @Test
    fun jsonCallsDecodeTheOutputAndRefuseWhatIsNotJson() =
        runBlocking<Unit> {
            val init = InitIn(1u, "t", JsonObject(emptyMap()), SessionInfo("s1", "/w"), JsonObject(emptyMap()))
            // An echo of `InitIn` has no field of `InitOut`, so it reads as the default, as the archive's test found.
            PluginHost("t", FakeInstance(), 1.seconds).use { host -> assertEquals(InitOut(), host.init(init)) }

            val garbage = FakeInstance(setOf("cox_render")) { _, _, _ -> "not json".encodeToByteArray() }
            PluginHost("t", garbage, 1.seconds).use { host ->
                val render = PluginExport("cox_render", Int.serializer(), Int.serializer())
                assertFailsWith<PluginError.Payload> { host.call(Lane.CONTROL, render, 1, 1.seconds) }
                assertFailsWith<PluginError.MissingExport> { host.init(init) }
            }
        }
}
