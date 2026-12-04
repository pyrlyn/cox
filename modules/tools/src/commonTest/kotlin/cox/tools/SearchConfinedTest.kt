package cox.tools

import cox.protocol.ToolError
import cox.protocol.ToolException
import cox.search.SearchEntry
import cox.search.SearchKind
import cox.search.SearchRoot
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull

class SearchConfinedTest {
    private val swap = Swap()
    private val roots = listOf(ROOT)

    @Test
    fun aFileSwappedToASymlinkAfterTheListingIsSkippedNotRead() =
        runTest {
            val path = swap.file("sub/leak.txt", "nothing here")
            val search = SearchConfined(swap.files, roots, ROOT)
            assertEquals(listOf(SearchEntry("leak.txt", SearchKind.FILE)), search.list("$ROOT/sub"))
            swap.swapLeaf("sub/leak.txt")
            assertNull(search.read(path))
        }

    @Test
    fun aDirectorySwappedToASymlinkAfterTheListingIsSkippedNotListed() =
        runTest {
            swap.file("sub/a.txt", "x")
            val search = SearchConfined(swap.files, roots, ROOT)
            swap.swapParent("sub")
            assertNull(search.list("$ROOT/sub"))
        }

    @Test
    fun theRootFailingIsTheCallsFailure() =
        runTest {
            val path = swap.file("only.txt", "x")
            val search = SearchConfined(swap.files, roots, path)
            swap.swapLeaf("only.txt")
            val failure = assertFailsWith<ToolException> { search.read(path) }
            assertIs<ToolError.Confined>(failure.error)
        }

    @Test
    fun aSymlinkIsListedAsNeitherFileNorDirectory() =
        runTest {
            swap.file("a.txt", "x")
            swap.tree.link("$ROOT/link", "$OUTSIDE/secret.txt")
            val entries = SearchConfined(swap.files, roots, ROOT).list(ROOT)
            assertEquals(
                listOf(SearchEntry("a.txt", SearchKind.FILE), SearchEntry("link", SearchKind.OTHER)),
                entries,
            )
        }

    @Test
    fun aSearchRootKnowsItsKindAndTheDirectoriesAboveIt() =
        runTest {
            swap.file("a/b/c.txt", "x")
            assertEquals(SearchRoot(ROOT, SearchKind.DIRECTORY), swap.files.searchRoot(roots, ROOT))
            assertEquals(
                SearchRoot("$ROOT/a/b", SearchKind.DIRECTORY, listOf(ROOT, "$ROOT/a")),
                swap.files.searchRoot(roots, "$ROOT/a/b"),
            )
            assertEquals(
                SearchRoot("$ROOT/a/b/c.txt", SearchKind.FILE, listOf(ROOT, "$ROOT/a", "$ROOT/a/b")),
                swap.files.searchRoot(roots, "$ROOT/a/b/c.txt"),
            )
        }

    @Test
    fun theTimeOfAnEntryComesFromTheTree() =
        runTest {
            val path = swap.file("a.txt", "x")
            swap.tree.touch(path, 77L)
            assertEquals(77L, SearchConfined(swap.files, roots, ROOT).modifiedNanos(path))
            assertContentEquals("x".encodeToByteArray(), SearchConfined(swap.files, roots, ROOT).read(path))
        }
}
