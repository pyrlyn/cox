package cox.ext

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.io.files.Path
import platform.posix.symlink
import platform.posix.unlink
import kotlin.test.Test
import kotlin.test.assertEquals

class SymlinkTest {
    @OptIn(ExperimentalForeignApi::class)
    @Test
    fun aSymlinkedDuplicateLoadsOnce() =
        scratch { root ->
            write(Path(root, "AGENTS.md"), "Shared.\n")
            assertEquals(0, symlink(Path(root, "AGENTS.md").toString(), Path(root, "CLAUDE.md").toString()))
            val loaded = Instructions.load(InstructionRoots(null, null, root, root), BUDGET)
            assertEquals(listOf("AGENTS.md"), loaded.files)
            // kotlinx-io follows links, so the scratch cleanup cannot see this one once its target is gone.
            assertEquals(0, unlink(Path(root, "CLAUDE.md").toString()))
        }

    private companion object {
        const val BUDGET = 8000
    }
}
