package cox.jsonrpc

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * A pipe that hands out [input] [step] bytes at a time, so lines arrive split across reads, and keeps what is
 * written.
 */
private class BytePipe(
    private val input: ByteArray,
    private val step: Int = 3,
) : Pipe {
    private var at = 0
    val written = StringBuilder()

    override suspend fun read(buffer: ByteArray): Int {
        if (at >= input.size) return -1
        val count = minOf(step, buffer.size, input.size - at)
        input.copyInto(buffer, 0, at, at + count)
        at += count
        return count
    }

    override suspend fun write(bytes: ByteArray) {
        written.append(bytes.decodeToString())
    }

    override suspend fun close(): Unit = Unit
}

internal fun json(text: String): JsonObject = Json.parseToJsonElement(text) as JsonObject

/** The stdio framing; the archive left it to its SDKs, so this test is new. */
class LineTransportTest {
    @Test
    fun strayLinesAreSkippedAndTheLastUnterminatedLineCounts() =
        runTest {
            val pipe = BytePipe("server starting\n{\"a\":1}\n\n[1]\n{\"b\":\"é\"}".encodeToByteArray())
            val transport = LineTransport(pipe)
            assertEquals(json("""{"a":1}"""), transport.receive())
            assertEquals(json("""{"b":"é"}"""), transport.receive())
            assertNull(transport.receive())
            transport.send(json("""{"c":2}"""))
            assertEquals("{\"c\":2}\n", pipe.written.toString())
        }

    @Test
    fun aLineOverTheLimitIsDroppedAndTheNextOneIsRead() =
        runTest {
            val long = "x".repeat(LIMIT + 1)
            val endless = "x".repeat(LIMIT * 5)
            val fits = "y".repeat(LIMIT)
            val input = "a\n$long\n$fits\n$endless\n$long\n\nb\n$endless"
            val lines = PipeLines(BytePipe(input.encodeToByteArray()), LIMIT)
            assertEquals(listOf("a", fits, "", "b", null), List(5) { lines.next() })
        }

    @Test
    fun theTransportDropsAMessageOverTheLimitAndGoesOn() =
        runTest {
            val huge = "{\"a\":\"${"x".repeat(OVER_THE_LIMIT)}\"}\n"
            val transport = LineTransport(BytePipe((huge + "{\"b\":1}\n").encodeToByteArray(), step = Int.MAX_VALUE))
            assertEquals(json("""{"b":1}"""), transport.receive())
            assertNull(transport.receive())
        }

    private companion object {
        const val LIMIT = 20
        const val OVER_THE_LIMIT = 16 * 1024 * 1024
    }
}
