package cox.tools

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class WorkspaceFilesTest {
    private val swap = Swap()

    @Test
    fun theAtPickerGetsWhatGlobWouldFindRelativeAndSortedWithoutLinks() =
        runTest {
            swap.file(".gitignore", "ignored.rs\n")
            swap.file("src/main.rs", "")
            swap.file("src/ignored.rs", "")
            swap.file("README.md", "")
            swap.tree.link("$ROOT/link", "$OUTSIDE/secret.txt")
            assertEquals(listOf(".gitignore", "README.md", "src/main.rs"), workspaceFiles(swap.files, ROOT))
        }

    @Test
    fun aRootThatCannotBeListedOffersNothing() =
        runTest {
            assertEquals(emptyList(), workspaceFiles(swap.files, "$ROOT/missing"))
        }
}
