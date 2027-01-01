package cox.core

import cox.protocol.ArchiveId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

private const val FILL = """{"color":"red","opacity":1,"blend":"multiply"}"""

/** One JSON value as lines (the archive's `json_tree.rs`). */
class JsonFoldTest {
    private val id = ArchiveId("01ARZ3NDEKTSV4RRFFQ69G5FAV")

    private fun row(
        id: Int,
        name: String,
    ): String = """{"id":"r$id","name":"$name","type":"ROW","fill":$FILL,"visible":true}"""

    private fun folded(json: String): String = assertNotNull(JsonFold.lines(json)).joinToString("\n")

    @Test
    fun repeatedFieldsAreWrittenOnceWhateverTheirOrder() {
        val fill = """{"opacity":1,"blend":"multiply","color":"red"}"""
        val reordered = """{"visible":true,"fill":$fill,"type":"ROW","id":"r2"}"""

        assertEquals(
            """
            VARS
            v1 $FILL
            ELEMENTS
            e1 fill=v1 visible=true
            [ROW] "A" #r1 template=e1
            [ROW] #r2 template=e1
            [ROW] "C" #r3 template=e1
            """.trimIndent(),
            folded("[${row(1, "A")},$reordered,${row(3, "C")}]"),
        )
    }

    @Test
    fun aFieldUsedOnceStaysInItsLine() {
        val note = """{"id":"n1","type":"NOTE","blurb":"only here","at":[1.50,2e3]}"""

        assertEquals(
            """[NOTE] #n1 blurb="only here" at=[1.50,2e3]""",
            folded("[${row(1, "A")},${row(2, "B")},$note]").lines().last(),
        )
    }

    /** A node is a line even when all of it repeats: two names in a row would say nothing. */
    @Test
    fun equalNodesKeepALineEach() {
        val lines = folded(List(4) { row(1, "A") }.joinToString(",", "[", "]")).lines()

        assertEquals(List(4) { """[ROW] "A" #r1 template=e1""" }, lines.takeLast(4))
    }

    @Test
    fun childrenAreIndentedUnderTheirNode() {
        val group = """{"type":"GROUP","children":[${row(2, "B")},${row(3, "C")}]}"""

        assertEquals(
            """
            [PAGE] "Home"
              [ROW] "A" #r1 template=e1
              [GROUP]
                [ROW] "B" #r2 template=e1
                [ROW] "C" #r3 template=e1
            """.trimIndent().lines(),
            folded("""{"type":"PAGE","name":"Home","children":[${row(1, "A")},$group]}""").lines().takeLast(5),
        )
    }

    /** `"1"` is not `1`, and a value called `v1` is not the first shared one. */
    @Test
    fun aStringThatReadsLikeSomethingElseIsQuoted() {
        val odd = """{"id":"1","n":"1","m":1,"t":"true","r":"v1","e":"","k k":"a\nb","type":"OBJ"}"""

        assertEquals(
            """[OBJ] #"1" n="1" m=1 t="true" r="v1" e="" "k k"="a\nb" type=OBJ""",
            folded("[${row(1, "A")},${row(2, "B")},${row(3, "C")},$odd]").lines().last(),
        )
    }

    @Test
    fun whatDoesNotGetShorterStaysJson() {
        val table = List(9) { """{"name":"a","age":1,"city":"x"}""" }.joinToString(",", "[", "]")

        assertNull(JsonFold.lines(table))
        assertNull(JsonFold.lines("""{"a":[1,2],"b":"c d"}"""))
    }

    @Test
    fun aTextThatIsNotOneJsonValueIsLeftAlone() {
        val words = List(50) { "INFO" }.joinToString(",", "[", "]")

        assertNull(JsonFold.lines(words))
        assertNull(JsonFold.lines("[1d,${"2h,".repeat(50)}3]"))
        assertNull(JsonFold.lines("${row(1, "A")}\n${row(2, "B")}"))
        assertNull(JsonFold.lines("42"))
        assertNull(JsonFold.lines(""))
    }

    /** The output of a command may nest as deep as it likes. */
    @Test
    fun aDeepValueIsLeftAlone() {
        val depth = 200_000

        assertNull(JsonFold.lines("[".repeat(depth) + "1" + "]".repeat(depth)))
    }

    /** A dump on one line had no line the cut could keep. */
    @Test
    fun aFoldIsCutLikeOtherLinesAndNamesItsRow() {
        val json = (1..40).joinToString(",", "[", "]") { row(it, "R$it") }

        assertEquals(
            """
            VARS
            v1 $FILL
            ELEMENTS
            e1 fill=v1 visible=true
            [ROW] "R1" #r1 template=e1
            [… 5 KiB archived; JSON folded; expand #$id]
            [ROW] "R40" #r40 template=e1
            """.trimIndent(),
            VisibleText.json(json, id, VisibleLimits(300, 5, 1)),
        )
        assertEquals(json, VisibleText.of(json, id, VisibleLimits(300, 5, 1)))
    }

    /** The marker is part of the price. */
    @Test
    fun aFoldThatSavesLessThanItsMarkerIsNotShown() {
        val json = """[{"a":{"k":"12345"},"b":2},{"a":{"k":"12345"},"b":2}]"""

        assertNotNull(JsonFold.lines(json))
        assertNull(VisibleText.json(json, id, VisibleLimits(1000, 9, 9)))
    }
}
