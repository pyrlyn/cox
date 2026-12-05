package cox.pluginhost

import cox.pluginapi.FsCaps
import cox.protocol.ToolError
import cox.protocol.ToolException
import cox.sandbox.PosixPathProbe
import cox.sandbox.confine
import fs.createDirAll
import fs.isDir
import kotlinx.io.files.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

// Ported from the archive's `fs.rs` tests, against the project's own path guard rather than a stand-in.
class MountsTest {
    private fun roots(root: String): FsRoots {
        val workspace = "$root/ws"
        createDirAll(Path("$workspace/.git"))
        createDirAll(Path("$workspace/out"))
        return FsRoots(workspace, "$root/data") { base, input -> confine(PosixPathProbe, listOf(base), base, input) }
    }

    private fun caps(
        read: List<String> = emptyList(),
        write: List<String> = emptyList(),
    ) = FsCaps(read, write)

    @Test
    fun fsWriteThatReachesDotGitOrDotCoxIsRefused() =
        scratch { root ->
            val roots = roots(root)
            for (bad in listOf("\$WORKSPACE", "\$WORKSPACE/.git", "\$WORKSPACE/.git/hooks")) {
                assertFailsWith<FsError.Protected>(bad) { computeMounts("p", false, caps(write = listOf(bad)), roots) }
            }
            createDirAll(Path("${roots.workspace}/out/sub/.cox"))
            val nested =
                assertFailsWith<FsError.Protected> {
                    computeMounts("p", false, caps(write = listOf("\$WORKSPACE/out")), roots)
                }
            assertEquals("fs.write root \"\$WORKSPACE/out\" would make .git or .cox writable", nested.message)

            createDirAll(Path("${roots.workspace}/clean"))
            computeMounts("p", false, caps(write = listOf("\$WORKSPACE/clean")), roots)
        }

    @Test
    fun anEscapingDataRootCreatesNothingOutside() =
        scratch { root ->
            val roots = roots(root)

            assertFailsWith<FsError.Confined> {
                computeMounts("p", false, caps(write = listOf("\$PLUGIN_DATA/../../escape")), roots)
            }

            assertFalse(exists("$root/escape"), "created before confine ran")
        }

    @Test
    fun readsMountReadOnlyAndAWriteRootIsNotMountedTwice() =
        scratch { root ->
            val roots = roots(root)
            val ws = roots.workspace

            val mounts =
                computeMounts(
                    "p",
                    false,
                    caps(read = listOf("\$WORKSPACE", "\$WORKSPACE/out"), write = listOf("\$WORKSPACE/out")),
                    roots,
                )

            assertEquals(
                WasiMounts(true, listOf(Mount("$ws/out", "/workspace/out", false), Mount(ws, "/workspace", true))),
                mounts,
            )
        }

    @Test
    fun pluginDataIsCreatedAndWritableEvenUnderDotCox() =
        scratch { root ->
            val roots = FsRoots("$root/ws", "$root/.cox/plugin-data", roots(root).confine)

            val mounts = computeMounts("p", false, caps(write = listOf("\$PLUGIN_DATA/cache")), roots)

            assertTrue(isDir(Path("$root/.cox/plugin-data/p/cache")))
            assertEquals(listOf(Mount("$root/.cox/plugin-data/p/cache", "/data/cache", false)), mounts.mounts)
        }

    @Test
    fun wasiIsOnOnlyForTheFlagOrAGrant() =
        scratch { root ->
            val roots = roots(root)

            assertEquals(WasiMounts(false), computeMounts("p", false, FsCaps(), roots))
            assertEquals(WasiMounts(true), computeMounts("p", true, FsCaps(), null))
            assertTrue(computeMounts("p", false, caps(read = listOf("\$WORKSPACE")), roots).wasi)
        }

    @Test
    fun aGrantWithoutRootsOrOutsideConfineIsRefused() =
        scratch { root ->
            val roots = roots(root)

            assertFailsWith<FsError.NoRoots> { computeMounts("p", false, caps(read = listOf("\$WORKSPACE")), null) }
            val deny =
                FsRoots(roots.workspace, roots.dataBase) { _, _ -> throw ToolException(ToolError.Denied("nope")) }
            val refused =
                assertFailsWith<FsError.Confined> {
                    computeMounts("p", false, caps(read = listOf("\$WORKSPACE")), deny)
                }
            assertIs<FsError.Confined>(refused)
            assertEquals("\$WORKSPACE", refused.root)
            val outside =
                assertFailsWith<FsError.Root> { computeMounts("p", false, caps(read = listOf("/etc")), roots) }
            assertEquals("fs root \"/etc\" must start with \$WORKSPACE or \$PLUGIN_DATA", outside.message)
        }

    @Test
    fun aLinkOutOfTheWorkspaceIsRefusedByTheGuard() =
        scratch { root ->
            val roots = roots(root)
            createDirAll(Path("$root/elsewhere"))
            fs.symlink(Path("$root/elsewhere"), Path("${roots.workspace}/away"))

            assertFailsWith<FsError.Confined> {
                computeMounts("p", false, caps(read = listOf("\$WORKSPACE/away")), roots)
            }
        }
}
