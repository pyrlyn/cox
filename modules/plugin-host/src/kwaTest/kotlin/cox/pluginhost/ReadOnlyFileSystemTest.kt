package cox.pluginhost

import kwa.wasi.Errno
import kwa.wasi.TimeChange
import kwa.wasi.WasiException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

class ReadOnlyFileSystemTest {
    private fun refused(block: () -> Unit) {
        assertEquals(Errno.Permission, assertFailsWith<WasiException> { block() }.errno)
    }

    @Test
    fun aReadOnlyMountReadsAndListsAndChangesNothing() =
        scratch { root ->
            write(root, "notes.txt", "hello")
            val (preopen) = preopens(listOf(Mount(root, "/workspace", readOnly = true)))
            val files = preopen.fileSystem
            assertEquals("/workspace", preopen.guestPath)
            assertIs<ReadOnlyFileSystem>(files)

            val file =
                files.openFile(
                    listOf("notes.txt"),
                    read = true,
                    write = false,
                    create = false,
                    exclusive = false,
                    truncate = false,
                )
            val buffer = ByteArray(5)
            assertEquals(5, file.read(0, buffer, 0, 5))
            assertEquals("hello", buffer.decodeToString())
            assertEquals(listOf("notes.txt"), files.list(emptyList()).map { it.name })

            refused {
                files.openFile(
                    listOf("notes.txt"),
                    read = true,
                    write = true,
                    create = false,
                    exclusive = false,
                    truncate = false,
                )
            }
            refused {
                files.openFile(
                    listOf("new.txt"),
                    read = false,
                    write = false,
                    create = true,
                    exclusive = false,
                    truncate = false,
                )
            }
            refused { file.write(0, buffer, 0, 1) }
            refused { file.setSize(0) }
            refused { file.setTimes(TimeChange.Now, TimeChange.Now) }
            refused { files.createDirectory(listOf("dir")) }
            refused { files.unlink(listOf("notes.txt")) }
            refused { files.rename(listOf("notes.txt"), listOf("moved.txt")) }
            refused { files.symlink("notes.txt", listOf("link")) }
            file.close()
            assertEquals("hello", fs.readText(kotlinx.io.files.Path("$root/notes.txt")))
        }

    @Test
    fun aWritableMountIsThePlainHostDirectoryAndAMissingOneFailsTheLoad() =
        scratch { root ->
            assertIs<kwa.wasi.HostFileSystem>(
                preopens(listOf(Mount(root, "/data", readOnly = false))).single().fileSystem,
            )

            val missing = assertFailsWith<PluginError.Load> { preopens(listOf(Mount("$root/none", "/data", false))) }
            assertEquals(true, missing.message?.startsWith("plugin failed to load: cannot mount $root/none: "))
        }
}
