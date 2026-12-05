package cox.pluginhost

import cox.protocol.contentDigest
import fs.listDir
import fs.symlink
import kotlinx.io.files.Path
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

// The archive's `plugin_install_git_*` tests, below the command line.
class GitFetchTest {
    @Test
    fun aTagIsClonedWithoutItsGitFolderAndTheCommitIsRecorded() =
        scratch { root ->
            val repo = Repo("$root/repo", demoFiles())
            write("$root/plain", MANIFEST_FILE, MANIFEST_BODY)
            write("$root/plain", "plugin.wasm", "dummy wasm bytes")

            fetched("$root/home", checkedGit(repo.url, "v1", ".")) {
                assertEquals(repo.commit, it.commit)
                assertFalse(exists("${it.root}/.git"))
                assertEquals(packageDigest("$root/plain"), packageDigest(it.root), "the same files digest alike")
            }
        }

    @Test
    fun aFullCommitHashIsFetched() =
        scratch { root ->
            val repo = Repo("$root/repo", demoFiles())

            fetched("$root/home", checkedGit(repo.url, repo.commit, ".")) {
                assertEquals(repo.commit, it.commit)
                assertTrue(exists("${it.root}/$MANIFEST_FILE"))
            }
        }

    @Test
    fun aBranchIsRefusedSoUpdateNeverFollowsAMovingTarget() =
        scratch { root ->
            val repo = Repo("$root/repo", demoFiles())

            val said = message { fetchWith("$root/home", checkedGit(repo.url, "stable", ".")) }

            assertContains(said, "names a branch")
        }

    @Test
    fun aRevThatIsNeitherATagNorACommitIsRefused() =
        scratch { root ->
            val repo = Repo("$root/repo", demoFiles())

            for (rev in listOf("nope", "abc123", repo.commit.take(12))) {
                val said = message { fetchWith("$root/home", checkedGit(repo.url, rev, ".")) }
                assertTrue("neither a tag of that repository nor a full commit hash" in said, rev)
            }
        }

    @Test
    fun aSubfolderIsThePackageRootAndASymlinkedOneIsRefused() =
        scratch { root ->
            val repo = Repo("$root/repo", demoFiles().mapKeys { "sub/${it.key}" })
            symlink(Path("$root/outside"), Path("${repo.work}/link"))
            symlink(Path("$root/outside"), Path("${repo.work}/sub/inner"))
            git(repo.work, "add", "-A")
            git(repo.work, "commit", "--quiet", "-m", "two")
            git(repo.work, "tag", "v2")
            git(repo.work, "push", "--quiet", repo.bare, "v2")

            fetched("$root/home", checkedGit(repo.url, "v1", "sub")) {
                assertTrue(it.root.endsWith("/clone/sub"), it.root)
                assertTrue(exists("${it.root}/$MANIFEST_FILE"))
            }
            assertContains(message { fetchWith("$root/home", checkedGit(repo.url, "v2", "link")) }, "not a directory")
            assertContains(
                message { fetchWith("$root/home", checkedGit(repo.url, "v2", "sub")) },
                "link or a special file",
            )
        }

    @Test
    fun aMissingRepositoryIsAFailureNotAHang() =
        scratch { root ->
            val said = message { fetchWith("$root/home", checkedGit("file://$root/nowhere.git", "v1", ".")) }

            assertContains(said, "git ls-remote failed")
        }

    @Test
    fun gitRunsWithNoPromptNoOuterRepositoryAndNoOptionFromAUrl() =
        scratch { root ->
            val seen = ArrayList<Invocation>()
            val runner =
                CommandRunner { call ->
                    seen += call
                    Completed(false, "", "fatal: no access")
                }

            val said =
                message {
                    fetchWith(
                        "$root/home",
                        checkedGit("https://example.test/r.git", "v1", "."),
                        runner = runner,
                    )
                }

            assertContains(said, "fatal: no access")
            val call = seen.single()
            assertEquals("git", call.program)
            assertEquals("0", call.env["GIT_TERMINAL_PROMPT"])
            assertTrue(call.env.getValue("GIT_CEILING_DIRECTORIES").endsWith("/.staging"), call.env.toString())
            assertTrue(call.unset.containsAll(listOf("GIT_DIR", "GIT_WORK_TREE", "GIT_INDEX_FILE")))
            assertEquals(listOf("-c", "core.fsmonitor=false", "ls-remote"), call.args.take(3))
            assertEquals("--", call.args[call.args.size - 2], "the URL follows `--`, so it is never an option")
        }

    @Test
    fun aFolderIsNeverFetched() =
        scratch { root ->
            assertContains(message { fetchWith("$root/home", InstallSource.Folder(root)) }, "installed in place")
        }
}
