package cox.tools

import cox.protocol.Workspace
import cox.sandbox.testkit.FakeNode
import cox.syntax.Outlines
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private const val ROOMY = 10_000
private const val TIGHT = 200
private const val FILES = 20

/** What the map lists, in which order and how much of it (the archive's `repomap.rs`). */
class RepoMapBuilderTest {
    private val swap = Swap()
    private val keywords = Outlines(parser = null)

    private suspend fun map(
        budget: Int = ROOMY,
        workspace: Workspace = Workspace(cwd = ROOT, roots = listOf(ROOT)),
        changed: List<String>? = null,
        admits: (String) -> Boolean = { true },
    ): String {
        val git: (suspend (String, List<String>) -> String?)? =
            changed?.let { paths ->
                { _, args ->
                    when {
                        "rev-parse" in args -> "\n"
                        "log" in args -> paths.joinToString("\u0000", postfix = "\u0000")
                        else -> ""
                    }
                }
            }
        return RepoMapBuilder(swap.files, keywords, git).map(workspace, budget, admits)
    }

    private fun paths(map: String): List<String> = map.lines().filter { it.isNotEmpty() && !it.startsWith(" ") }

    @Test
    fun filesGoInPathOrderWithWhatTheyDefine() =
        runTest {
            swap.file("c.rs", "pub fn c() {}\n\n\n  fn inner() {}\n")
            swap.file("b/x.txt", "nothing\n")
            swap.file("a.rs", "pub fn a() {}\n")
            val expected = "a.rs\n  1-1: pub fn a() {}\nb/x.txt\nc.rs\n  1-1: pub fn c() {}\n  4-4: fn inner() {}\n"
            assertEquals(expected, map())
            assertEquals(expected, map(), "the same tree gives the same bytes")
        }

    @Test
    fun recentlyChangedFilesLead() =
        runTest {
            listOf("a.rs", "b.rs", "m.rs", "z.rs").forEach { swap.file(it, "") }
            // A file that is gone by now takes no place.
            val changed = listOf("m.rs", "gone.rs", "z.rs")
            assertEquals(listOf("m.rs", "z.rs", "a.rs", "b.rs"), paths(map(changed = changed)))
        }

    @Test
    fun whatTheWalkOrReadWouldNotShowIsNotListed() =
        runTest {
            swap.file(".gitignore", "ignored.rs\n")
            swap.file(".git/config", "fn git() {}")
            swap.file("ignored.rs", "fn ignored() {}")
            swap.file("src/a.rs", "")
            swap.file("big.rs", "fn big() {}\n" + "//\n".repeat(VISIBLE_CAP_BYTES))
            swap.tree.put("$ROOT/blob.bin", FakeNode.File(ByteArray(TIGHT)))
            swap.file("two\nlines.rs", "")
            swap.file("turned\u202Ers.rs", "")
            swap.tree.link("$ROOT/link.rs", "$OUTSIDE/secret.txt")
            swap.tree.link("$ROOT/outside", OUTSIDE)
            val changed = listOf("ignored.rs", "link.rs", "outside/secret.txt", "../outside/secret.txt", "src/a.rs")
            assertEquals(listOf("src/a.rs", ".gitignore"), paths(map(changed = changed)))
        }

    @Test
    fun aFileThatIsNotAdmittedIsNeitherShownNorCounted() =
        runTest {
            (1..FILES).forEach { swap.file("secret/$it.rs", "fn secret() {}") }
            swap.file("open.rs", "fn open() {}")
            assertEquals("open.rs\n  1-1: fn open() {}\n", map { "secret" !in it })
            assertEquals("… 1 more files\n", map(budget = 1) { "secret" !in it })
        }

    @Test
    fun theBudgetEndsTheMapAndALineCountsTheRest() =
        runTest {
            (1..FILES).forEach { swap.file("f${it + FILES}.rs", "pub fn f$it() {}\n") }
            val map = map(TIGHT)
            val shown = map.lines().count { it.endsWith(".rs") }
            val last = map.trimEnd('\n').lines().last()
            assertEquals("… ${FILES - shown} more files", last)
            assertTrue(map.removeSuffix("$last\n").encodeToByteArray().size <= TIGHT, map)
            assertTrue(shown > 1, map)
            assertEquals("", map(budget = 0))
        }

    @Test
    fun aFileWithTooManyDefinitionsIsListedByItsPathAndTheMapGoesOn() =
        runTest {
            swap.file("a.rs", "pub fn long_enough_to_count() {}\n".repeat(FILES))
            swap.file("b.rs", "pub fn b() {}\n")
            assertEquals("a.rs\nb.rs\n  1-1: pub fn b() {}\n", map(TIGHT))
        }

    @Test
    fun aRowIsCutAndLosesWhatLooksLikeASecret() =
        runTest {
            swap.file("env.sh", "export TOKEN=hunter2\n")
            swap.file("key.rs", "fn key(\u001B[31m) { \"sk-abcdefghijklmnop\" }\n")
            swap.file("long.rs", "fn ${"x".repeat(ROOMY / 2)}() {}\n")
            val map = map()
            assertTrue("  1-1: export TOKEN\n" in map, map)
            assertTrue("fn key() { \"\u00ABredacted\u00BB\" }" in map, map)
            assertFalse("hunter2" in map || "sk-abc" in map, map)
            assertTrue(map.lines().all { it.length <= TIGHT }, map)
        }

    @Test
    fun aSessionInASubdirectoryMapsItUnderTheIgnoreFilesAboveIt() =
        runTest {
            swap.file(".gitignore", "*.log\n")
            swap.file("top.rs", "")
            swap.file("sub/a.rs", "")
            swap.file("sub/a.log", "")
            assertEquals(listOf("a.rs"), paths(map(workspace = Workspace(cwd = "$ROOT/sub", roots = listOf(ROOT)))))
        }

    @Test
    fun aWorkingDirectoryOutsideTheRootsHasNoMap() =
        runTest {
            swap.file("a.rs", "")
            assertEquals("", map(workspace = Workspace(cwd = OUTSIDE, roots = listOf(ROOT))))
            assertEquals("", map(workspace = Workspace(cwd = "$ROOT/gone", roots = listOf(ROOT))))
        }
}
