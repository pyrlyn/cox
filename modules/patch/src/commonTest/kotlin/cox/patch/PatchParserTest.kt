package cox.patch

import cox.protocol.ToolError
import cox.protocol.ToolException
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

class PatchParserTest {
    private fun parse(src: String): Patch = V4a.parse(src)

    private fun denial(src: String): String {
        val error = assertFailsWith<ToolException> { parse(src) }.error
        return assertIs<ToolError.Denied>(error).why
    }

    @Test
    fun parsesCodexDocumentedShape() {
        val patch =
            parse(
                "*** Begin Patch\n" +
                    "*** Add File: new.py\n" +
                    "+print(1)\n" +
                    "*** Update File: old.py\n" +
                    "*** Move to: moved.py\n" +
                    "@@ class Foo\n" +
                    "@@     def bar():\n" +
                    "-        return 1\n" +
                    "+        return 2\n" +
                    "*** Delete File: gone.py\n" +
                    "*** End Patch",
            )
        assertEquals(3, patch.ops.size)
        assertEquals(FileOp.Add("new.py", listOf("print(1)")), patch.ops[0])
        val update = assertIs<FileOp.Update>(patch.ops[1])
        assertEquals("moved.py", update.moveTo)
        assertEquals(listOf("class Foo", "    def bar():"), update.hunks[0].context)
        assertEquals(1, patch.deletes)
    }

    @Test
    fun bareAtMarkerAndEndOfFileSurvive() {
        val patch = parse("*** Begin Patch\n*** Update File: a\n@@\n x\n+y\n*** End of File\n*** End Patch")
        val update = assertIs<FileOp.Update>(patch.ops[0])
        assertEquals(listOf(""), update.hunks[0].context)
        assertTrue(update.hunks[0].eof, "`*** End of File` must survive the parse")
    }

    @Test
    fun trailingCarriageReturnsSurviveTheRoundTrip() {
        val src = "*** Begin Patch\n*** Add File: a\n+x\r\r\n*** Update File: b\n@@\n y\r\n*** End Patch\r\n"
        val patch = parse(src)
        assertEquals(FileOp.Add("a", listOf("x\r\r")), patch.ops[0])
        assertEquals(patch, parse(patch.toText()))
    }

    @Test
    fun rejectsProseAroundThePatch() {
        val sources =
            listOf(
                "here you go:\n*** Begin Patch\n*** Delete File: a\n*** End Patch",
                "*** Begin Patch\n*** Delete File: a\n*** End Patch\nhope that helps",
                "*** Begin Patch\n*** Delete File: a",
                "*** Begin Patch\n*** Update File: a\n@@\nnot a hunk line\n*** End Patch",
                "*** Begin Patch\n*** Update File: a\n*** End Patch",
            )
        for (src in sources) {
            assertFailsWith<ToolException>("should have been rejected: $src") { parse(src) }
        }
    }

    @Test
    fun errorsNameTheOneBasedSourceLine() {
        assertEquals(
            "invalid patch at line 2: expected `*** Begin Patch`",
            denial("\nhere you go:\n*** Begin Patch"),
        )
        assertEquals(
            "invalid patch at line 3: unterminated patch: expected `*** End Patch`",
            denial("*** Begin Patch\n*** Delete File: a"),
        )
        assertEquals(
            "invalid patch at line 2: expected `*** Add/Delete/Update File:`",
            denial("*** Begin Patch\nstray\n*** End Patch"),
        )
        assertEquals(
            "invalid patch at line 3: `*** Update File` with no `@@` hunk",
            denial("*** Begin Patch\n*** Update File: a\n*** End Patch"),
        )
        assertEquals(
            "invalid patch at line 4: hunk line must start with ` `, `-` or `+`",
            denial("*** Begin Patch\n*** Update File: a\n@@\nnot a hunk line\n*** End Patch"),
        )
        assertEquals(
            "invalid patch at line 4: empty `@@` hunk",
            denial("*** Begin Patch\n*** Update File: a\n@@\n*** End Patch"),
        )
        assertEquals(
            "invalid patch at line 4: trailing text after `*** End Patch`",
            denial("*** Begin Patch\n*** End Patch\n\nhope that helps"),
        )
    }

    @Test
    fun anEmptyLineInAHunkIsAContextLine() {
        val patch = parse("*** Begin Patch\n*** Update File: a\n@@\n a\n\n-b\n*** End Patch")
        val hunk = assertIs<FileOp.Update>(patch.ops[0]).hunks[0]
        assertEquals(listOf(HunkLine.Keep("a"), HunkLine.Keep(""), HunkLine.Del("b")), hunk.lines)
    }

    @Test
    fun touchedPathsIncludeMoveTargets() {
        val patch =
            parse(
                "*** Begin Patch\n*** Update File: a\n*** Move to: b\n@@\n-x\n+y\n*** Delete File: c\n*** End Patch",
            )
        assertEquals(listOf("a", "b", "c"), patch.touchedPaths)
    }

    @Test
    fun printingThenParsingIsTheIdentity() {
        val random = Random(SEED)
        repeat(ROUNDS) {
            val patch = Patch(List(random.nextInt(0, MAX_OPS)) { randomOp(random) })
            val printed = patch.toText()
            assertEquals(patch, parse(printed), "printed:\n$printed")
        }
    }

    @Test
    fun printingAnAcceptedPatchIsIdempotent() {
        val random = Random(SEED)
        val fragments =
            listOf(
                "*** End of File",
                "*** Add File: a",
                "*** Delete File: b c",
                "*** Update File: d",
                "*** Move to: e",
                "@@",
                "@@ a b",
                " a@*\r",
                "-ab",
                "+a ",
                "*@\r a",
            )
        var accepted = 0
        repeat(ROUNDS * ROUNDS) {
            // Wrapped in the markers so a useful share of the random bodies is accepted.
            val body = List(random.nextInt(0, MAX_FRAGMENTS)) { fragments.random(random) }
            val src = (listOf("*** Begin Patch") + body + "*** End Patch").joinToString("\n")
            val patch = runCatching { parse(src) }.getOrNull() ?: return@repeat
            accepted++
            assertEquals(patch, parse(patch.toText()), "printed:\n${patch.toText()}")
        }
        assertTrue(accepted > 0, "the generator must produce some acceptable patches")
    }

    private fun randomText(random: Random): String {
        val alphabet = "ab @*+-"
        return CharArray(random.nextInt(0, MAX_TEXT)) { alphabet.random(random) }.concatToString()
    }

    private fun randomOp(random: Random): FileOp =
        when (random.nextInt(0, OP_KINDS)) {
            0 -> {
                FileOp.Add("p/${random.nextInt(0, MAX_TEXT)}", List(random.nextInt(0, MAX_OPS)) { randomText(random) })
            }

            1 -> {
                FileOp.Delete("d/${random.nextInt(0, MAX_TEXT)}")
            }

            else -> {
                FileOp.Update(
                    "u/${random.nextInt(0, MAX_TEXT)}",
                    if (random.nextBoolean()) "m/${random.nextInt(0, MAX_TEXT)}" else null,
                    List(random.nextInt(1, MAX_OPS)) { randomHunk(random) },
                )
            }
        }

    private fun randomHunk(random: Random): Hunk =
        Hunk(
            List(random.nextInt(1, MAX_OPS)) { randomText(random) },
            List(random.nextInt(1, MAX_LINES)) {
                when (random.nextInt(0, OP_KINDS)) {
                    0 -> HunkLine.Keep(randomText(random))
                    1 -> HunkLine.Del(randomText(random))
                    else -> HunkLine.Add(randomText(random))
                }
            },
            random.nextBoolean(),
        )

    private companion object {
        const val SEED = 42
        const val ROUNDS = 40
        const val MAX_OPS = 4
        const val OP_KINDS = 3
        const val MAX_TEXT = 12
        const val MAX_LINES = 6
        const val MAX_FRAGMENTS = 8
    }
}
