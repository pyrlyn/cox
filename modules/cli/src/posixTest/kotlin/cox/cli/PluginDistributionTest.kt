package cox.cli

import cox.protocol.GrantScope
import cox.protocol.contentDigest
import cox.store.plugins
import cox.store.testkit.withHome
import cox.store.testkit.withStore
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

private const val URL = "https://example.test/demo.tar.gz"

private suspend fun Scratch.recordedSource(): JsonObject {
    val digest = listJson().row().text("digest")
    var source: JsonObject? = null
    withStore(home) {
        source =
            it
                .plugins()
                .grantGet("demo", GrantScope.User, digest)
                ?.source
                ?.jsonObject
    }
    return checkNotNull(source) { "no grant for $digest" }
}

private fun Scratch.staged(): Boolean = SystemFileSystem.exists(Path(home, "plugins", ".staging"))

private fun Scratch.installedIds(): List<String> =
    listJson().getValue("plugins").jsonArray.map {
        it.jsonObject.text("id")
    }

// `cox plugin install` from a git repository or an archive URL, and `update` of what that recorded: the archive's
// plugin_install_url_*, plugin_install_git_* and plugin_update_* tests through the command line, with no network.
class PluginDistributionTest {
    @Test
    fun aGitTagInstallsLikeAFolderAndRecordsWhatUpdateNeeds() =
        withHome { root ->
            val scratch = Scratch(root)
            val repo = Repo(scratch)

            val ran = scratch.plugin(fetching(), "install", repo.url, "--rev", "v1", "--yes")

            assertEquals(EXIT_OK, ran.exit, ran.err.toString())
            assertTrue(ran.out.any { it.startsWith("installed demo v0.1.0 (digest ") }, ran.out.toString())
            assertTrue("plugin demo enabled" in ran.out, ran.out.toString())
            assertEquals("granted", scratch.listJson().row().text("grant"))
            val source = scratch.recordedSource()
            assertEquals(
                listOf("git", repo.url.removePrefix("git+"), "v1", repo.commit(), "."),
                listOf("kind", "url", "rev", "commit", "path").map(source::text),
            )
            assertFalse(scratch.staged(), "staging is removed on every exit")
        }

    @Test
    fun aGitInstallDigestsAsTheSameFilesFromAFolder() =
        withHome { root ->
            val scratch = Scratch(root)
            val repo = Repo(scratch)
            val folder = scratch.installed("demo", scratch.source("same"))
            scratch.plugin("remove", "demo", "--yes")

            scratch.plugin(fetching(), "install", repo.url, "--rev", "v1", "--yes")

            assertEquals(folder, scratch.current(), "the .git folder is not part of the package")
        }

    @Test
    fun aBranchOrAMissingRevOrAStrayFlagIsRefusedWithNothingInstalled() =
        withHome { root ->
            val scratch = Scratch(root)
            val repo = Repo(scratch)
            git(repo.work, "branch", "stable")
            git(repo.work, "push", "--quiet", repo.bare.toString(), "stable")

            val branch = scratch.plugin(fetching(), "install", repo.url, "--rev", "stable", "--yes")
            val noRev = scratch.plugin(fetching(), "install", repo.url, "--yes")
            val stray = scratch.plugin(fetching(), "install", repo.work.toString(), "--rev", "v1", "--yes")

            assertTrue("names a branch" in branch.err.single(), branch.err.toString())
            assertTrue("--rev <tag|commit> is required" in noRev.err.single(), noRev.err.toString())
            assertTrue("apply only to a git+<url> source" in stray.err.single(), stray.err.toString())
            listOf(branch, noRev, stray).forEach { assertEquals(EXIT_FAILURE, it.exit) }
            assertEquals(emptyList(), scratch.installedIds())
            assertFalse(scratch.staged())
        }

    @Test
    fun anArchiveUrlInstallsAndRecordsItsUrlAndHash() =
        withHome { root ->
            val scratch = Scratch(root)
            val bytes = scratch.archive()
            val archives = ScriptedArchives(mutableMapOf(URL to bytes))

            val ran = scratch.plugin(fetching(archives), "install", URL, "--sha256", contentDigest(bytes), "--yes")

            assertEquals(EXIT_OK, ran.exit, ran.err.toString())
            assertEquals(listOf(URL), archives.asked)
            assertEquals("granted", scratch.listJson().row().text("grant"))
            val source = scratch.recordedSource()
            assertEquals(listOf("url", URL, contentDigest(bytes)), listOf("kind", "url", "sha256").map(source::text))
            assertFalse(scratch.staged())
        }

    @Test
    fun aUrlThatIsNotHttpsOrHasNoHashIsRefusedBeforeAnythingIsFetched() =
        withHome { root ->
            val scratch = Scratch(root)
            val archives = ScriptedArchives()
            val hash = contentDigest(ByteArray(0))
            val lines =
                listOf(
                    listOf("http://example.test/demo.tar.gz", "--sha256", hash),
                    listOf("file:///tmp/demo.tar.gz", "--sha256", hash),
                    listOf(URL),
                    listOf(URL, "--sha256", "abc"),
                )

            for (line in lines) {
                val ran = scratch.pluginLine(fetching(archives), listOf("install") + line + "--yes")
                assertEquals(EXIT_FAILURE, ran.exit, line.toString())
                assertEquals(1, ran.err.size, ran.err.toString())
            }

            assertEquals(emptyList(), archives.asked)
            assertEquals(emptyList(), scratch.installedIds())
        }

    @Test
    fun aHashThatDiffersInstallsNothing() =
        withHome { root ->
            val scratch = Scratch(root)
            val archives = ScriptedArchives(mutableMapOf(URL to scratch.archive()))

            val ran =
                scratch.plugin(
                    fetching(archives),
                    "install",
                    URL,
                    "--sha256",
                    contentDigest(ByteArray(1)),
                    "--yes",
                )

            assertEquals(EXIT_FAILURE, ran.exit)
            assertTrue("sha256 mismatch" in ran.err.single(), ran.err.toString())
            assertEquals(emptyList(), scratch.installedIds())
            assertFalse(scratch.staged())
        }

    @Test
    fun aFetchedPackageAsksForItsCapabilitiesLikeALocalOne() =
        withHome { root ->
            val scratch = Scratch(root)
            val bytes = scratch.archive()
            val devices = fetching(ScriptedArchives(mutableMapOf(URL to bytes)))
            val line = listOf("install", URL, "--sha256", contentDigest(bytes))

            val declined = scratch.pluginLine(devices, line, listOf("n"))
            assertTrue("plugin demo not enabled" in declined.out, declined.out.toString())
            assertEquals("needs_approval", scratch.listJson().row().text("grant"))

            val approved = scratch.pluginLine(devices, line, listOf("y"))
            assertTrue("plugin demo enabled" in approved.out, approved.out.toString())
            assertEquals("granted", scratch.listJson().row().text("grant"))
        }

    @Test
    fun updatingAnArchiveSourceKeepsItOnTheSameBytesAndRefusesOtherBytesAtTheUrl() =
        withHome { root ->
            val scratch = Scratch(root)
            val bytes = scratch.archive()
            val archives = ScriptedArchives(mutableMapOf(URL to bytes))
            val devices = fetching(archives)
            scratch.plugin(devices, "install", URL, "--sha256", contentDigest(bytes), "--yes")
            val old = scratch.current()

            val same = scratch.plugin(devices, "update", "demo")
            assertTrue("plugin demo is up to date ($old)" in same.out, same.out.toString())
            assertEquals(2, archives.asked.size)

            archives.bodies[URL] = scratch.archive("rebuilt wasm bytes")
            val other = scratch.plugin(devices, "update", "demo", "--yes")

            assertEquals(EXIT_FAILURE, other.exit)
            assertTrue(
                other.out.any { "sha256 mismatch" in it && "a new version installs with" in it },
                other.out.toString(),
            )
            assertEquals(old, scratch.current())
            assertFalse(scratch.staged())
        }

    @Test
    fun updatingAGitSourceFollowsAMovedTagAndAsksAgain() =
        withHome { root ->
            val scratch = Scratch(root)
            val repo = Repo(scratch)
            val devices = fetching()
            scratch.plugin(devices, "install", repo.url, "--rev", "v1", "--yes")
            val old = scratch.current()
            assertTrue("up to date" in scratch.plugin(devices, "update", "demo").out.joinToString())

            repo.moveTag("rebuilt wasm bytes")
            val check = scratch.plugin(devices, "update", "demo", "--check").out
            assertTrue(check.any { it.startsWith("plugin demo: $old -> ") }, check.toString())
            assertEquals(old, scratch.current(), "--check changes nothing")

            val headless = scratch.plugin(devices, "update", "demo").out
            assertTrue(
                "warning: update for demo waits for approval: run `cox plugin update demo`" in headless,
                headless.toString(),
            )
            assertEquals(old, scratch.current())

            scratch.plugin(devices, "update", "demo", "--yes")
            assertNotEquals(old, scratch.current())
            assertEquals(repo.commit(), scratch.recordedSource().text("commit"), "the grant now names the new commit")
            assertFalse(scratch.staged())
        }

    @Test
    fun aRecordedSourceThatNoLongerPassesIsNotFetched() =
        withHome { root ->
            val scratch = Scratch(root)
            val bytes = scratch.archive()
            val archives = ScriptedArchives(mutableMapOf(URL to bytes))
            scratch.plugin(fetching(archives), "install", URL, "--sha256", contentDigest(bytes), "--yes")
            val digest = scratch.listJson().row().text("digest")
            withStore(scratch.home) { store ->
                val grants = store.plugins()
                val grant = checkNotNull(grants.grantGet("demo", GrantScope.User, digest))
                val source = grant.source.jsonObject.toMutableMap()
                source["url"] = JsonPrimitive("http://example.test/demo.tar.gz")
                grants.grantPut(grant.copy(source = JsonObject(source)))
            }
            archives.asked.clear()

            val ran = scratch.plugin(fetching(archives), "update", "demo", "--yes")

            assertEquals(EXIT_FAILURE, ran.exit)
            assertTrue(ran.out.any { "must be https" in it }, ran.out.toString())
            assertEquals(emptyList(), archives.asked)
        }
}
