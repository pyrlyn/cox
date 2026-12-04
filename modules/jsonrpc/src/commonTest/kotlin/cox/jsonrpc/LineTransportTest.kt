package cox.jsonrpc

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * A pipe that hands out [input] a few bytes at a time, so lines arrive split across reads, and keeps what is
 * written.
 */
private class BytePipe(
    private val input: ByteArray,
) : Pipe {
    private var at = 0
    val written = StringBuilder()

    override suspend fun read(buffer: ByteArray): Int {
        if (at >= input.size) return -1
        val count = minOf(STEP, buffer.size, input.size - at)
        input.copyInto(buffer, 0, at, at + count)
        at += count
        return count
    }

    override suspend fun write(bytes: ByteArray) {
        written.append(bytes.decodeToString())
    }

    override suspend fun close(): Unit = Unit

    private companion object {
        const val STEP = 3
    }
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
}
