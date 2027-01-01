package cox.tools

import cox.protocol.Concurrency
import cox.protocol.Images
import cox.protocol.Risk
import cox.protocol.ToolError
import cox.protocol.ToolException
import cox.sandbox.testkit.FakeNode
import cox.syntax.Outlines
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** A PNG signature and a tail with NUL bytes: without the image path it would be refused as binary. */
private val PNG = byteArrayOf(0x89.toByte()) + "PNG\r\n\u001a\n\u0000\u0000\u0000\rIHDR".encodeToByteArray()

private const val RUST_FIXTURE =
    "struct Foo;\n\nimpl Foo {\n    fn bar(&self) -> u32 {\n        1\n    }\n\n    fn baz(&self) {}\n}\n\n" +
        "impl Other {\n    fn baz(&self) {}\n}\n"

/** The tree a Rust grammar gives [RUST_FIXTURE], built by hand. */
private val RUST_TREE =
    fixedOutlines(
        definition("struct_item", "Foo", 0..0),
        definition(
            "impl_item",
            "Foo",
            2..8,
            definition("function_item", "bar", 3..5),
            definition("function_item", "baz", 7..7),
            field = "type",
        ),
        definition("impl_item", "Other", 10..12, definition("function_item", "baz", 11..11), field = "type"),
    )

internal fun read(
    path: String,
    vararg more: Pair<String, Any>,
): JsonElement =
    buildJsonObject {
        put("path", path)
        for ((key, value) in more) {
            when (value) {
                is String -> put(key, value)
                is Boolean -> put(key, value)
                else -> error("unsupported $value")
            }
        }
    }

class ReadToolTest {
    private val swap = Swap()
    private val tool = ReadTool(swap.files, Outlines(parser = null))

    private fun deniedWhy(error: ToolError): String = assertIs<ToolError.Denied>(error).why

    @Test
    fun readRangedReadReturnsOnlyTheRequestedLines() =
        runTest {
            swap.file("f.txt", (1..10).joinToString("") { "line$it\n" })

            val out = tool.output(read("f.txt", "lines" to "3-5"), swap.cx())

            for (n in 3..5) assertTrue("$n\tline$n" in out.text, out.text)
            assertFalse("line1\n" in out.text, out.text)
            assertFalse("line6" in out.text, out.text)
            assertTrue("lines 3-5 of 10 total" in out.text, out.text)
            assertEquals(buildJsonObject { put("lines", 10) }, out.structured)
        }

    @Test
    fun readWholeFileNumbersEveryLineAndGivesTheTotal() =
        runTest {
            swap.file("f.txt", "a\r\nb")

            assertEquals("1\ta\n2\tb\n\n[2 lines total]", tool.output(read("f.txt"), swap.cx()).text)
        }

    @Test
    fun readOfAnEmptyFileSaysSo() =
        runTest {
            swap.file("e.txt", "")

            val out = tool.output(read("e.txt"), swap.cx())

            assertEquals("(empty file, 0 lines)", out.text)
            assertEquals(buildJsonObject { put("lines", 0) }, out.structured)
        }

    @Test
    fun readIgnoresARangeThatDoesNotParseAndClampsOneThatOverruns() =
        runTest {
            swap.file("f.txt", "a\nb\nc\n")

            assertTrue("[3 lines total]" in tool.output(read("f.txt", "lines" to "5-2"), swap.cx()).text)
            assertTrue("[3 lines total]" in tool.output(read("f.txt", "lines" to "x"), swap.cx()).text)
            val clamped = tool.output(read("f.txt", "lines" to " 2 - 99 "), swap.cx()).text
            assertTrue(clamped.startsWith("2\tb\n3\tc\n\n[showing lines 2-3 of 3 total]"), clamped)
        }

    @Test
    fun readCapsAHugeFileAtALineBoundary() =
        runTest {
            swap.file("big.txt", "0123456789".repeat(10).plus("\n").repeat(1000))

            val text = tool.output(read("big.txt"), swap.cx()).text

            assertTrue(text.encodeToByteArray().size < VISIBLE_CAP_BYTES + 200)
            val kept = text.substringBefore("\n\n[... truncated")
            assertTrue(kept.lines().last().endsWith("0123456789"), "cut inside a line")
            val last = kept.lines().size
            assertEquals(
                "\n\n[... truncated at $VISIBLE_CAP_BYTES bytes, lines 1-$last of 1000 shown; " +
                    "continue with `lines: \"${last + 1}-${last + 400}\"`]",
                text.removePrefix(kept),
            )
        }

    // Following the trailers reads the file once: no gap and no line twice.
    @Test
    fun readGoesThroughAHugeFileByTheRangesItNames() =
        runTest {
            swap.file("big.txt", (1..1000).joinToString("") { "$it ${"x".repeat(99)}\n" })

            val seen = mutableListOf<Int>()
            var range = "1-1000"
            var followed = 0
            while (seen.size < 1000) {
                val text = tool.output(read("big.txt", "lines" to range), swap.cx()).text
                seen += text.substringBefore("\n\n[").lines().map { it.substringBefore('\t').toInt() }
                val named = Regex("continue with `lines: \"([0-9-]+)\"`").find(text)
                if (named != null) followed++
                range = named?.groupValues?.get(1) ?: "${seen.size + 1}-1000"
            }

            assertEquals((1..1000).toList(), seen)
            assertTrue(followed > 0, "a cut read names the range to go on with")
        }

    @Test
    fun readSaysWhenOneLineIsLongerThanTheCap() =
        runTest {
            swap.file("long.txt", "é".repeat(VISIBLE_CAP_BYTES) + "\nend\n")

            val first = tool.output(read("long.txt"), swap.cx()).text
            val alone = tool.output(read("long.txt", "lines" to "1-1"), swap.cx()).text

            assertTrue(first.startsWith("1\té") && '\uFFFD' !in first, "a character is never cut in two")
            val trailer = "\n\n[... truncated at $VISIBLE_CAP_BYTES bytes, lines 1-1 of 2 shown, line 1 in part"
            assertTrue(first.endsWith("$trailer; continue with `lines: \"2-2\"`]"), first.takeLast(200))
            assertTrue(alone.endsWith("$trailer]"), alone.takeLast(200))
        }

    @Test
    fun readCapsAnOutlineWithoutOfferingARange() =
        runTest {
            swap.file("big.rs", (1..1000).joinToString("") { "pub fn f$it(${"x".repeat(80)}) {}\n" })

            val text = tool.output(read("big.rs", "mode" to "outline"), swap.cx()).text

            assertTrue(text.endsWith("re-read with a narrower `lines=` range for the rest]"), text.takeLast(200))
        }

    @Test
    fun readBinaryFileIsRejectedWithBinaryError() =
        runTest {
            swap.tree.put("$ROOT/f.bin", FakeNode.File(byteArrayOf(0, 1, 2, 3, 0, 5)))

            assertEquals(ToolError.Binary, tool.failure(read("f.bin"), swap.cx()))
        }

    @Test
    fun readPngReturnsStructuredImage() =
        runTest {
            swap.tree.put("$ROOT/shot.png", FakeNode.File(PNG))

            val out = tool.output(read("shot.png", "lines" to "1-2"), swap.cx())

            assertTrue(out.text.startsWith("image/png, 16 B"), out.text)
            assertTrue("`lines`" in out.text, out.text)
            val image = assertNotNull(Images.takeStructured(out))
            assertEquals("image/png", image.mediaType)
            val expected = Images.toStructured("image/png", PNG)["image"]?.jsonObject
            assertEquals(expected?.get("data_b64")?.jsonPrimitive?.content, image.dataB64)
        }

    @Test
    fun readImageSizeIsShortAndHuman() =
        runTest {
            swap.tree.put("$ROOT/a.png", FakeNode.File(PNG + ByteArray(49_342)))

            assertEquals("image/png, 48.2 KiB", tool.output(read("a.png"), swap.cx()).text)
        }

    @Test
    fun readOversizedImageIsTooLarge() =
        runTest {
            swap.tree.put("$ROOT/big.png", FakeNode.File(PNG.copyOf(Images.MAX_BYTES + 1)))

            val cap = Images.MAX_BYTES.toLong()
            assertEquals(ToolError.TooLarge(cap + 1, cap), tool.failure(read("big.png"), swap.cx()))
        }

    @Test
    fun readConfinementRefusesAPathOutsideTheRoot() =
        runTest {
            assertIs<ToolError.Confined>(tool.failure(read("../outside.txt"), swap.cx()))
        }

    @Test
    fun readOutlineListsDefinitionLinesWithTheirSpanAndTheTotal() =
        runTest {
            swap.file("x.rs", "pub fn a() {}\n\n  fn b() {}\n")

            val text = tool.output(read("x.rs", "mode" to "outline"), swap.cx()).text

            assertEquals("1-1: pub fn a() {}\n3-3: fn b() {}\n\n[outline of 3 lines total]", text)
        }

    @Test
    fun readSymbolReturnsOnlyTheUniqueMethod() =
        runTest {
            swap.file("f.rs", RUST_FIXTURE)

            val text = ReadTool(swap.files, RUST_TREE).output(read("f.rs", "symbol" to "Foo::bar"), swap.cx()).text

            assertTrue("4\t    fn bar(&self) -> u32 {" in text, text)
            assertTrue("6\t    }" in text, text)
            assertFalse("struct Foo" in text, text)
            assertFalse("fn baz" in text, text)
            assertTrue("lines 4-6 of 13 total" in text, text)
        }

    @Test
    fun readSymbolListsEveryMatchWhenAmbiguous() =
        runTest {
            swap.file("f.rs", RUST_FIXTURE)

            val why = deniedWhy(ReadTool(swap.files, RUST_TREE).failure(read("f.rs", "symbol" to "baz"), swap.cx()))

            assertTrue("matches 2 definitions" in why, why)
            assertTrue("8-8: Foo::baz" in why, why)
            assertTrue("12-12: Other::baz" in why, why)
        }

    @Test
    fun readSymbolMissingNamesTheClosestDefinitions() =
        runTest {
            swap.file("f.rs", RUST_FIXTURE)

            val tool = ReadTool(swap.files, RUST_TREE)
            val why = deniedWhy(tool.failure(read("f.rs", "symbol" to "Foo::bax"), swap.cx()))

            assertTrue("not found" in why, why)
            assertTrue("Foo::bar" in why, why)
            assertEquals(4, why.lines().size, "three closest definitions after the first line: $why")
        }

    @Test
    fun readSymbolOnAFileWithoutAGrammarSaysSo() =
        runTest {
            swap.file("f.txt", "hello\n")

            val why = deniedWhy(tool.failure(read("f.txt", "symbol" to "hello"), swap.cx()))

            assertTrue(".rs, .ts" in why, why)
        }

    @Test
    fun readWithAnchorsPrefixesEachLineWithItsHash() =
        runTest {
            swap.file("f.txt", "a\nb\n")

            val text = tool.output(read("f.txt", "anchors" to true), swap.cx()).text

            assertTrue(text.startsWith("1:${lineHash("a")}→a\n2:${lineHash("b")}→b\n"), text)
        }

    @Test
    fun readRefusesAnOptionOfTheWrongType() =
        runTest {
            swap.file("f.txt", "a\n")
            val numeric =
                buildJsonObject {
                    put("path", "f.txt")
                    put("lines", 5)
                }

            assertEquals(
                ToolError.Denied("invalid input: \"lines\" must be a string"),
                tool.failure(numeric, swap.cx()),
            )
            assertEquals(
                ToolError.Denied("invalid input: \"anchors\" must be a boolean"),
                tool.failure(read("f.txt", "anchors" to "yes"), swap.cx()),
            )
        }

    @Test
    fun readIsAParallelReadOfThePathItNames() {
        assertEquals(Risk.READ_ONLY, tool.spec.risk)
        assertEquals(Concurrency.PARALLEL, tool.spec.concurrency)
        assertEquals("src/a.kt", tool.subject(read("src/a.kt")))
        val properties = (tool.spec.inputSchema as JsonObject)["properties"]?.jsonObject
        assertEquals(setOf("anchors", "lines", "mode", "path", "symbol"), properties?.keys)
    }

    @Test
    fun readRefusesAPathSwappedToASymlinkAfterConfine() =
        runTest {
            swap.file("secret.txt", "mine")
            swap.file("sub/secret.txt", "mine")
            val leaf = swap.confined("secret.txt")
            val nested = swap.confined("sub/secret.txt")
            swap.swapLeaf("secret.txt")
            swap.swapParent("sub")

            for (path in listOf(leaf, nested)) {
                val error = assertFailsWith<ToolException> { tool.readAt(listOf(ROOT), path, ReadRequest()) }.error
                assertIs<ToolError.Confined>(error, path)
            }
        }
}
