package cox.tools

import cox.protocol.ToolError
import cox.protocol.ToolOutput
import cox.syntax.Outlines
import cox.syntax.TreeSitterParser
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

private const val RUST_FIXTURE =
    "struct Foo;\n\nimpl Foo {\n    fn bar(&self) -> u32 {\n        1\n    }\n\n    fn baz(&self) {}\n}\n\n" +
        "impl Other {\n    fn baz(&self) {}\n}\n"
private const val TS_FIXTURE =
    "export class Box {\n  open(): void {\n    go();\n  }\n\n  close(): void {}\n}\n\nfunction helper() {}\n"

/** `read` by symbol over the real tree-sitter grammars, which exist on the native targets only. */
class ReadSymbolGrammarTest {
    private val swap = Swap()
    private val tool = ReadTool(swap.files, Outlines(TreeSitterParser))

    private suspend fun readSymbol(
        name: String,
        source: String,
        symbol: String,
    ): ToolOutput {
        swap.file(name, source)
        return tool.output(read(name, "symbol" to symbol), swap.cx())
    }

    private suspend fun refusal(
        name: String,
        source: String,
        symbol: String,
    ): String {
        swap.file(name, source)
        return assertIs<ToolError.Denied>(tool.failure(read(name, "symbol" to symbol), swap.cx())).why
    }

    @Test
    fun readSymbolReturnsOnlyTheUniqueRustMethod() =
        runTest {
            val text = readSymbol("f.rs", RUST_FIXTURE, "Foo::bar").text

            assertTrue("4\t    fn bar(&self) -> u32 {" in text, text)
            assertTrue("6\t    }" in text, text)
            assertFalse("struct Foo" in text, text)
            assertFalse("fn baz" in text, text)
            assertTrue("lines 4-6 of 13 total" in text, text)
        }

    @Test
    fun readSymbolListsEveryRustMatchWhenAmbiguous() =
        runTest {
            val why = refusal("f.rs", RUST_FIXTURE, "baz")

            assertTrue("matches 2 definitions" in why, why)
            assertTrue("8-8: Foo::baz" in why, why)
            assertTrue("12-12: Other::baz" in why, why)
        }

    @Test
    fun readSymbolMissingInRustNamesTheClosestDefinitions() =
        runTest {
            val why = refusal("f.rs", RUST_FIXTURE, "Foo::bax")

            assertTrue("not found" in why, why)
            assertTrue("Foo::bar" in why, why)
        }

    @Test
    fun readSymbolReturnsTheUniqueTypescriptMethodWithADotPath() =
        runTest {
            val text = readSymbol("f.ts", TS_FIXTURE, "Box.open").text

            assertTrue("2\t  open(): void {" in text, text)
            assertTrue("4\t  }" in text, text)
            assertFalse("close" in text, text)
        }

    @Test
    fun readSymbolListsTypescriptMatchesWhenAmbiguous() =
        runTest {
            val why = refusal("f.ts", "$TS_FIXTURE\nclass Other {\n  close(): void {}\n}\n", "close")

            assertTrue("Box::close" in why, why)
            assertTrue("Other::close" in why, why)
        }

    @Test
    fun readSymbolMissingInTypescriptIsDeniedWithClosest() =
        runTest {
            val why = refusal("f.ts", TS_FIXTURE, "helpr")

            assertTrue("not found" in why && "helper" in why, why)
        }
}
