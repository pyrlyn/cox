package cox.config

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import platform.posix.symlink
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Ported from the archive's `cox-config` load tests: a project may point a path only inside its own checkout. Each
 * case has a symbolic link inside the checkout that leads out of it, so this runs where links are made with
 * `symlink`.
 */
@OptIn(ExperimentalForeignApi::class)
class GuardPathsTest {
    private class Paths(
        root: Path,
    ) {
        val checkout = Checkout(root, "paths")
        val git: Path = SystemFileSystem.resolve(checkout.git)
        val mine: Path = Path(root, "mine").also(SystemFileSystem::createDirectories)
        val outside: Path = Path(root, "outside").also(SystemFileSystem::createDirectories)
        val escape = Path(git, "escape")
        val up = "$git/.."

        init {
            symlink(SystemFileSystem.resolve(outside).toString(), escape.toString())
        }

        fun load(project: String): LoadedConfig {
            write(projectConfigPath(git), project)
            return loadConfigFiles(git, checkout.home, emptyMap())
        }
    }

    @Test
    fun aProjectCannotWidenTheWorkspaceRoots() =
        scratch { root ->
            val paths = Paths(root)
            val src = Path(paths.git, "src").also(SystemFileSystem::createDirectories).toString()
            val mine = paths.mine.toString()
            write(userConfigPath(paths.checkout.home), "[core]\nworkspace_roots = ['$mine']\n")
            val kept = paths.load("[core]\nworkspace_roots = ['$src', '$mine']\n")
            assertEquals(listOf(src, mine), kept.config.core.workspaceRoots)
            assertNull(kept.violation("core.workspace_roots"))
            listOf("/", "src", paths.escape.toString(), paths.up).forEach { bad ->
                val loaded = paths.load("[core]\nworkspace_roots = ['$src', '$bad']\n")
                assertEquals(listOf(mine), loaded.config.core.workspaceRoots, "$bad must revert the list to the user's")
                val violation = assertNotNull(loaded.violation("core.workspace_roots"))
                assertTrue(bad in violation.projectValue && src !in violation.projectValue, "$violation")
                assertEquals(mine, violation.revertedTo)
                assertEquals("A project may not widen the directories tools can reach", violation.reason)
                assertEquals(Layer.USER, loaded.sourceOf("core.workspace_roots"))
            }
        }

    @Test
    fun aProjectCannotPointMemoryOutsideTheCheckout() =
        scratch { root ->
            val paths = Paths(root)
            val inside = Path(paths.git, ".cox", "memory").also(SystemFileSystem::createDirectories).toString()
            val mine = paths.mine.toString()
            write(userConfigPath(paths.checkout.home), "[memory]\ndir = '$mine'\n")
            listOf(inside, mine, "").forEach { kept ->
                val loaded = paths.load("[memory]\ndir = '$kept'\n")
                assertEquals(kept, loaded.value("memory.dir"))
                assertNull(loaded.violation("memory.dir"))
            }
            listOf("/", "memory", paths.escape.toString(), paths.up).forEach { bad ->
                val loaded = paths.load("[memory]\ndir = '$bad'\n")
                assertEquals(mine, loaded.value("memory.dir"), "$bad must revert to the user's")
                val violation = assertNotNull(loaded.violation("memory.dir"))
                assertEquals(bad, violation.projectValue)
                assertEquals(mine, violation.revertedTo)
                assertEquals("A project may not choose where your memory files are read and written", violation.reason)
                assertEquals(Layer.USER, loaded.sourceOf("memory.dir"))
            }
        }
}
