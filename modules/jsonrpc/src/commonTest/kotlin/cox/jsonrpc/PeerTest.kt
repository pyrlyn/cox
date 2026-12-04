package cox.jsonrpc

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

private const val CANCEL = "\$/cancel_request"

/** Records the notifications it is given and answers `echo` with its params, `fail` with an error. */
private class Recorder : RequestHandler {
    val notes = Channel<String>(Channel.UNLIMITED)
    val started = CompletableDeferred<Unit>()
    val stopped = CompletableDeferred<Unit>()

    override suspend fun handle(
        method: String,
        params: JsonObject?,
    ): JsonElement =
        when (method) {
            "echo" -> params ?: JsonObject(emptyMap())
            "hang" -> hang()
            else -> throw RpcException(RpcError(RpcError.METHOD_NOT_FOUND, "method not found: $method"))
        }

    override suspend fun notified(
        method: String,
        params: JsonObject?,
    ) {
        notes.send(method)
    }

    private suspend fun hang(): JsonElement {
        started.complete(Unit)
        try {
            awaitCancellation()
        } finally {
            stopped.complete(Unit)
        }
    }
}

private fun CoroutineScope.peers(handler: RequestHandler): Pair<Peer, Peer> {
    val (near, far) = ChannelTransport.pair()
    val client = Peer(near, this, Recorder(), CANCEL)
    val server = Peer(far, this, handler, CANCEL)
    client.start()
    server.start()
    return client to server
}

class PeerTest {
    @Test
    fun aRequestIsAnsweredAndAnErrorAnswerIsThrown() =
        runTest {
            val (client, server) = peers(Recorder())
            assertEquals(json("""{"a":1}"""), client.request("echo", json("""{"a":1}""")))
            val failed = assertFailsWith<RpcException> { client.request("nope", null) }
            assertEquals(RpcError.METHOD_NOT_FOUND, failed.error.code)
            client.close()
            server.close()
        }

    @Test
    fun notificationsArriveInOrder() =
        runTest {
            val recorder = Recorder()
            val (client, server) = peers(recorder)
            client.notify("one")
            client.notify("two")
            assertEquals("one", recorder.notes.receive())
            assertEquals("two", recorder.notes.receive())
            client.close()
            server.close()
        }

    @Test
    fun aCancelledRequestIsWithdrawnOnTheFarSide() =
        runTest {
            val recorder = Recorder()
            val (client, server) = peers(recorder)
            val asking = async { client.request("hang", null) }
            recorder.started.await()
            asking.cancel()
            recorder.stopped.await()
            assertTrue(recorder.notes.tryReceive().isFailure, "the cancel is not handed to the handler")
            client.close()
            server.close()
        }

    @Test
    fun aClosedConnectionFailsWhatWaits() =
        runTest {
            val recorder = Recorder()
            val (client, server) = peers(recorder)
            // Inside the coroutine, so the failure is the assertion's and does not cancel the test.
            val asking =
                async {
                    assertFailsWith<ClosedException> {
                        client.request("hang", JsonObject(mapOf("x" to JsonPrimitive(1))))
                    }
                }
            recorder.started.await()
            server.close()
            asking.await()
            yield()
            assertFailsWith<ClosedException> { client.request("echo", null) }
        }

    @Test
    fun aMalformedErrorAnswerFailsOnlyItsRequest() =
        runTest {
            val (near, far) = ChannelTransport.pair()
            val client = Peer(near, this, Recorder(), CANCEL).also { it.start() }
            val asking = async { assertFailsWith<RpcException> { client.request("first", null) } }
            far.receive()
            far.send(json("""{"jsonrpc":"2.0","id":0,"error":{"code":{"x":1},"message":["no"]}}"""))
            assertEquals(RpcError(RpcError.INTERNAL_ERROR, ""), asking.await().error)
            val second = async { client.request("second", null) }
            far.receive()
            far.send(json("""{"jsonrpc":"2.0","id":1,"result":"ok"}"""))
            assertEquals(JsonPrimitive("ok"), second.await())
            client.close()
        }
}
