package cox.syntax

import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val RUST =
    "struct Foo;\n\nimpl Foo {\n    fn bar(&self) -> u32 {\n        1\n    }\n}\n\nfn bar() {}\n\n" +
        "impl<T> Other for Wrap<T> {\n    fn run(&self) {}\n}\n"
private const val TS = "export class Box {\n  open(): void {\n    go();\n  }\n}\n\nfunction open() {}\n"

private fun names(defs: List<Def>): List<String> = defs.map { it.name }

class OutlineGrammarTest {
    private val outlines = Outlines(TreeSitterParser)

    @Test
    fun outlineRustListsPubFnAndStruct() {
        val source = "pub struct Foo {\n    x: u32,\n}\n\npub fn bar(x: u32) -> u32 {\n    x + 1\n}\n"
        val out = outlines.outline("x.rs", source)
        assertContains(out, "1-3: pub struct Foo")
        assertContains(out, "5-7: pub fn bar(x: u32) -> u32")
    }

    @Test
    fun definitionsQualifyRustMethodsByTheirImplType() {
        val defs = assertNotNull(outlines.definitions("x.rs", RUST))
        assertEquals(listOf("Foo", "Foo", "Foo::bar", "bar", "Wrap", "Wrap::run"), names(defs))
        val method = defs.first { it.name == "Foo::bar" }
        assertEquals(4 to 6, method.start to method.end)
    }

    @Test
    fun definitionsQualifyTypescriptMethodsByTheirClass() {
        assertEquals(listOf("Box", "Box::open", "open"), names(assertNotNull(outlines.definitions("x.ts", TS))))
    }

    @Test
    fun definitionsQualifyGoMethodsByTheirReceiver() {
        val source = "package p\n\ntype Box struct{}\n\nfunc (b *Box) Open() {}\n"
        assertEquals(listOf("Box", "Box::Open"), names(assertNotNull(outlines.definitions("x.go", source))))
    }

    @Test
    fun definitionsIsNullWithoutAGrammar() {
        assertNull(outlines.definitions("x.lua", "function f() end"))
    }

    @Test
    fun findSymbolAcceptsDotAndColonSeparatorsAndABareMethodName() {
        val defs = assertNotNull(outlines.definitions("x.ts", TS))
        assertEquals(2, findSymbol(defs, "Box.open").first().start)
        assertEquals(2, findSymbol(defs, "Box::open").first().start)
        assertEquals(1, findSymbol(assertNotNull(outlines.definitions("x.rs", RUST)), "run").size)
    }

    @Test
    fun findSymbolPrefersTheExactNameOverAMethodWithThatSuffix() {
        val hits = findSymbol(assertNotNull(outlines.definitions("x.rs", RUST)), "bar")
        assertEquals(listOf(9), hits.map { it.start })
    }

    @Test
    fun everyGrammarParsesItsOwnLanguage() {
        val samples =
            mapOf(
                Grammar.BASH to ("echo hi && rm -rf /tmp/x" to "program"),
                Grammar.GO to ("package p\n" to "source_file"),
                Grammar.PYTHON to ("def f():\n    pass\n" to "module"),
                Grammar.RUST to ("fn f() {}\n" to "source_file"),
                Grammar.TSX to ("const a = <b/>;\n" to "program"),
                Grammar.TYPESCRIPT to ("const a: number = 1;\n" to "program"),
            )
        for ((grammar, sample) in samples) {
            val root = assertNotNull(TreeSitterParser.parse(grammar, sample.first), "$grammar")
            assertEquals(sample.second, root.kind, "$grammar")
            assertTrue(!root.hasError, "$grammar: ${sample.first}")
        }
    }

    @Test
    fun aNodeReportsItsTextRowsAndFields() {
        val root = assertNotNull(TreeSitterParser.parse(Grammar.PYTHON, "# é\ndef name():\n    pass\n"))
        val function = root.namedChildren.first { it.kind == "function_definition" }
        assertEquals("name", function.child("name")?.text)
        assertEquals(1 to 2, function.startRow to function.endRow)
        assertEquals("def name():\n    pass", function.text)
        assertNull(function.child("no_such_field"))
    }

    @Test
    fun aBrokenCommandLineStillGivesATreeThatSaysSo() {
        val root = assertNotNull(TreeSitterParser.parse(Grammar.BASH, "echo \"unterminated"))
        assertTrue(root.hasError)
    }
}
