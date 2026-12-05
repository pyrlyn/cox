package cox.pluginhost

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val HASH = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
private const val COMMIT = "0123456789abcdef0123456789abcdef01234567"

private fun refusal(
    source: String,
    sha256: String? = null,
    rev: String? = null,
    path: String? = null,
): String = assertFailsWith<SourceRefused> { parseInstallSource(source, sha256, rev, path) }.message.orEmpty()

// The refusals of the archive's `plugin_fetch.rs` and `plugin_cmd::install`, checked before a byte is fetched.
class InstallSourceTest {
    @Test
    fun aFolderNeedsNoFlag() {
        val source = parseInstallSource("some/dir", null, null, null)

        assertEquals("some/dir", assertIs<InstallSource.Folder>(source).path)
    }

    @Test
    fun aUrlMustBeHttpsAndPinnedByAWholeHash() {
        val source = parseInstallSource("https://example.test/p.tar.gz", HASH.uppercase(), null, null)

        val archive = assertIs<InstallSource.Archive>(source)
        assertEquals(HASH, archive.sha256, "the digest is compared in lower case")
        assertTrue("must be https" in refusal("http://example.test/p.tar.gz", HASH))
        assertTrue("must be https" in refusal("file:///tmp/p.tar.gz", HASH))
        assertTrue("must be https" in refusal("ftp://example.test/p.tar.gz", HASH))
        assertTrue("--sha256 <hex> is required" in refusal("https://example.test/p.tar.gz"))
        assertTrue("64 hex digits" in refusal("https://example.test/p.tar.gz", HASH.take(63)))
        assertTrue("64 hex digits" in refusal("https://example.test/p.tar.gz", "z".repeat(HASH.length)))
    }

    @Test
    fun aGitSourceNeedsARevAndTakesNoHash() {
        val source = parseInstallSource("git+https://example.test/p.git", null, "v1.0", "sub/dir")

        val git = assertIs<InstallSource.Git>(source)
        assertEquals(Triple("https://example.test/p.git", "v1.0", "sub/dir"), Triple(git.url, git.rev, git.path))
        assertEquals(".", assertIs<InstallSource.Git>(parseInstallSource("git+file:///r", null, COMMIT, null)).path)
        assertTrue("--rev <tag|commit> is required" in refusal("git+https://example.test/p.git"))
        assertTrue("--sha256 applies only" in refusal("git+https://example.test/p.git", HASH, "v1"))
    }

    @Test
    fun theFlagsOfOneKindAreRefusedOnTheOthers() {
        assertTrue("--rev and --path apply only" in refusal("some/dir", rev = "v1"))
        assertTrue("--rev and --path apply only" in refusal("https://example.test/p.tar.gz", HASH, path = "x"))
        assertTrue("--sha256 applies only" in refusal("some/dir", sha256 = HASH))
    }

    @Test
    fun aGitUrlIsHttpsSshOrFileAndNeverATransportHelper() {
        for (url in listOf("https://h/r.git", "ssh://git@h/r.git", "file:///srv/r.git")) {
            parseInstallSource("git+$url", null, "v1", null)
        }
        for (url in listOf("http://h/r.git", "git://h/r.git", "ftp://h/r.git")) {
            assertTrue("must be https://, ssh:// or file://" in refusal("git+$url", rev = "v1"), url)
        }
        // `ext::` runs a command and `-` would be read as an option: neither has a scheme, so neither is a URL.
        assertTrue("is not a URL" in refusal("git+ext::sh -c touch% /tmp/x", rev = "v1"))
        assertTrue("is not a URL" in refusal("git+--upload-pack=x", rev = "v1"))
        assertTrue("is not a URL" in refusal("git+https://h/r .git", rev = "v1"))
        assertTrue("is not a URL" in refusal("git+git@h:r.git", rev = "v1"))
    }

    @Test
    fun aRevIsPlainText() {
        for (rev in listOf("v1.2.3", "release/1.0", "1.0+build-5", COMMIT)) {
            parseInstallSource("git+https://h/r.git", null, rev, null)
        }
        for (rev in listOf("", "-x", "a..b", "a b", "a;b", "a\nb", "é")) {
            assertTrue("is not a tag or a commit hash" in refusal("git+https://h/r.git", rev = rev), rev)
        }
    }

    @Test
    fun aPathStaysInsideTheClone() {
        for (path in listOf(".", "a", "a/b", "./a")) {
            parseInstallSource("git+https://h/r.git", null, "v1", path)
        }
        for (path in listOf("", "/etc", "..", "a/../..", "a/..", "a\\b")) {
            assertTrue("must stay inside the clone" in refusal("git+https://h/r.git", rev = "v1", path = path), path)
        }
    }

    @Test
    fun aRecordedSourceReadsBackAsTheSourceThatWroteIt() {
        val archive = checkedArchive("https://example.test/p.tar.gz", HASH)
        val git = checkedGit("file:///r", "v1", "sub")

        val backArchive = assertIs<InstallSource.Archive>(sourceFromRecord(recordOf(archive)))
        val backGit = assertIs<InstallSource.Git>(sourceFromRecord(recordOf(git, COMMIT)))

        assertEquals(archive.url to archive.sha256, backArchive.url to backArchive.sha256)
        assertEquals(Triple(git.url, git.rev, git.path), Triple(backGit.url, backGit.rev, backGit.path))
        assertEquals(COMMIT, (recordOf(git, COMMIT)["commit"] as JsonPrimitive).content)
    }

    @Test
    fun aRecordedFolderAndAnUnknownKindAreToldApart() {
        val folder = JsonObject(mapOf("kind" to JsonPrimitive("path"), "path" to JsonPrimitive("/p")))

        assertEquals("/p", assertIs<InstallSource.Folder>(sourceFromRecord(folder)).path)
        assertNull(sourceFromRecord(JsonObject(mapOf("kind" to JsonPrimitive("project")))))
        assertNull(sourceFromRecord(JsonObject(emptyMap())))
        assertNull(sourceFromRecord(null))
    }

    @Test
    fun aRecordThatNoLongerPassesIsRefusedNotFetched() {
        val http =
            JsonObject(
                mapOf(
                    "kind" to JsonPrimitive("url"),
                    "url" to JsonPrimitive("http://h/p"),
                    "sha256" to JsonPrimitive(HASH),
                ),
            )
        val noHash = JsonObject(mapOf("kind" to JsonPrimitive("url"), "url" to JsonPrimitive("https://h/p")))
        val branchy =
            JsonObject(
                mapOf(
                    "kind" to JsonPrimitive("git"),
                    "url" to JsonPrimitive("ext::sh -c x"),
                    "rev" to JsonPrimitive("v1"),
                    "path" to JsonPrimitive("."),
                ),
            )

        assertTrue("must be https" in assertFailsWith<SourceRefused> { sourceFromRecord(http) }.message.orEmpty())
        assertTrue("has no sha256" in assertFailsWith<SourceRefused> { sourceFromRecord(noHash) }.message.orEmpty())
        assertTrue("is not a URL" in assertFailsWith<SourceRefused> { sourceFromRecord(branchy) }.message.orEmpty())
    }
}
