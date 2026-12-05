package cox.pluginhost

import fs.createDirAll
import fs.isDir
import fs.joinPath
import fs.listDir
import fs.symlink
import kotlinx.io.IOException
import kotlinx.io.files.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

// Ported from the archive's `install.rs` tests.
class PluginFilesTest {
    @Test
    fun aStagedVersionDigestsTheSameAndLeavesNoTmp() =
        scratch { root ->
            val src = "$root/src"
            val digest = pack(src, "one")
            val plugin = pluginDir("$root/home", "demo")

            val dest = stagePackage(src, plugin, digest)

            assertEquals("$plugin/versions/${shortDigest(digest)}", dest)
            assertEquals(digest, packageDigest(dest))
            assertFalse(exists("$plugin/versions/${shortDigest(digest)}.tmp"))
        }

    @Test
    fun stageRefusesBytesThatDifferFromTheValidatedDigest() =
        scratch { root ->
            val src = "$root/src"
            val validated = pack(src, "one")
            pack(src, "two")
            val plugin = pluginDir("$root/home", "demo")

            assertFailsWith<IOException> { stagePackage(src, plugin, validated) }

            assertEquals(emptyList(), listDir(joinPath(plugin, "versions")), "nothing lands under the granted digest")
        }

    @Test
    fun stageCopiesNoLinkSoTheCopyDigestsAsTheSource() =
        scratch { root ->
            val src = "$root/src"
            write(root, "outside/secret", "kept out")
            pack(src, "one")
            symlink(Path("$root/outside/secret"), joinPath(src, "secret"))
            symlink(Path("$root/outside"), joinPath(src, "dir"))
            val digest = packageDigest(src)

            val dest = stagePackage(src, pluginDir("$root/home", "demo"), digest)

            assertEquals(listOf("bin", "plugin.toml"), listDir(Path(dest)).sorted())
            assertEquals(digest, packageDigest(dest))
        }

    @Test
    fun linkWritesAReadablePointerAndRepointingOverwritesIt() =
        scratch { root ->
            val plugin = pluginDir("$root/home", "demo")

            linkPackage(plugin, "$root/a")
            assertEquals("$root/a", readPointer(plugin, LINK_POINTER))
            linkPackage(plugin, "$root/b")
            assertEquals("$root/b", readPointer(plugin, LINK_POINTER))
        }

    @Test
    fun activateKeepsOnePreviousAndRollbackSwapsThePointers() =
        scratch { root ->
            val plugin = pluginDir("$root/home", "demo")
            val digests =
                listOf("one", "two", "three").map { wasm ->
                    val src = "$root/src-$wasm"
                    val digest = pack(src, wasm)
                    stagePackage(src, plugin, digest)
                    activateVersion(plugin, shortDigest(digest))
                    shortDigest(digest)
                }

            assertEquals(digests[2], readPointer(plugin, CURRENT_POINTER))
            assertEquals(digests[1], readPointer(plugin, PREVIOUS_POINTER))
            assertFalse(exists("$plugin/versions/${digests[0]}"))

            activateVersion(plugin, digests[1])

            assertEquals(digests[1], readPointer(plugin, CURRENT_POINTER))
            assertEquals(digests[2], readPointer(plugin, PREVIOUS_POINTER))
            assertTrue(isDir(Path("$plugin/versions/${digests[2]}")))
        }

    @Test
    fun removeDeletesThePluginDirectoryWithItsLinkPointer() =
        scratch { root ->
            val home = "$root/home"
            val plugin = pluginDir(home, "demo")
            val digest = pack("$root/src", "one")
            stagePackage("$root/src", plugin, digest)
            activateVersion(plugin, shortDigest(digest))
            linkPackage(plugin, "$root/src")

            removePlugin(home, "demo")

            assertFalse(exists(plugin))
            assertTrue(exists("$root/src/plugin.toml"), "the linked package is not the plugin's to delete")
            removePlugin(home, "demo")
            removePlugin(home, "ghost")
        }

    @Test
    fun removeRefusesAPluginDirectoryThatResolvesOutsideThePluginsRoot() =
        scratch { root ->
            val home = "$root/home"
            write(root, "outside/canary", "keep")
            createDirAll(Path(pluginsRoot(home)))
            symlink(Path("$root/outside"), Path(pluginDir(home, "evil")))

            assertFailsWith<IOException> { removePlugin(home, "evil") }

            assertTrue(exists("$root/outside/canary"), "the escaped target is untouched")
        }

    @Test
    fun removeDataDeletesOnlyThatPluginsDataAndRefusesAnIdThatClimbsOut() =
        scratch { root ->
            val home = "$root/home"
            write(home, "plugin-data/demo/cache/x", "x")
            write(home, "plugin-data/other/x", "x")
            write(home, "canary", "keep")

            removePluginData(home, "demo")
            removePluginData(home, "demo")

            assertFalse(exists("$home/plugin-data/demo"))
            assertTrue(exists("$home/plugin-data/other/x"))
            // A command-line id is unchecked: `..` names the home itself and `.` the data root.
            assertFailsWith<IOException> { removePluginData(home, "..") }
            assertFailsWith<IOException> { removePluginData(home, ".") }
            assertTrue(exists("$home/canary"))
            assertTrue(exists("$home/plugin-data/other/x"))
        }
}
