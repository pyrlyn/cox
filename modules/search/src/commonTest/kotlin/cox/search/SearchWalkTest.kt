package cox.search

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.measureTime

private suspend fun MemoryFiles.walk(
    root: String = "/r",
    vararg ancestors: String,
): List<String> = SearchWalk(this).files(root(root, *ancestors)).map { it.removePrefix("$root/") }

class SearchWalkTest {
    @Test
    fun walkerSkipsAGitDirectoryAtAnyDepth() =
        runTest {
            val files =
                MemoryFiles()
                    .file("/r/.git/hooks/pre-commit", "#!/bin/sh")
                    .file("/r/src/nested/.git/HEAD", "ref: x")
                    .file("/r/src/gitignore.rs", "// not git's own file")
            val paths = files.walk()
            assertTrue(paths.none { ".git" in it }, "walk listed a .git entry: $paths")
            assertTrue(paths.any { it.endsWith("gitignore.rs") }, "walk dropped an unrelated file: $paths")
        }

    @Test
    fun aGitFileIsSkippedLikeAGitDirectory() =
        runTest {
            val files = MemoryFiles().file("/r/wt/.git", "gitdir: /elsewhere").file("/r/wt/a.txt", "a")
            assertEquals(listOf("wt/a.txt"), files.walk())
        }

    @Test
    fun filesComeInPathOrderDepthFirstWithHiddenFilesIncluded() =
        runTest {
            val files =
                MemoryFiles()
                    .file("/r/readme.md", "")
                    .file("/r/nested/deep.rs", "")
                    .file("/r/.hidden", "")
                    .file("/r/a.b", "")
                    .file("/r/a/b", "")
            assertEquals(listOf(".hidden", "a/b", "a.b", "nested/deep.rs", "readme.md"), files.walk())
        }

    @Test
    fun aSymlinkOrOtherEntryIsNeverYielded() =
        runTest {
            val files = MemoryFiles().file("/r/a.txt", "").other("/r/link")
            assertEquals(listOf("a.txt"), files.walk())
        }

    @Test
    fun anUnreadableDirectoryIsSkippedNotFatal() =
        runTest {
            val files = MemoryFiles().file("/r/locked/x", "").file("/r/open/y", "")
            files.unreadable += "/r/locked"
            assertEquals(listOf("open/y"), files.walk())
        }

    @Test
    fun aFileRootIsItsOwnResultEvenWhenIgnored() =
        runTest {
            val files = MemoryFiles().file("/r/.gitignore", "*.log\n").file("/r/x.log", "")
            assertEquals(listOf("/r/x.log"), SearchWalk(files).files(files.root("/r/x.log", "/r")))
        }

    @Test
    fun aBasenamePatternMatchesAtAnyDepth() =
        runTest {
            val files =
                MemoryFiles()
                    .file("/r/.gitignore", "ignored.rs\n*.log\n")
                    .file("/r/src/ignored.rs", "")
                    .file("/r/src/deep/build.log", "")
                    .file("/r/src/kept.rs", "")
            assertEquals(listOf(".gitignore", "src/kept.rs"), files.walk())
        }

    @Test
    fun aNestedGitignoreAppliesBelowItsOwnDirectoryOnly() =
        runTest {
            val files =
                MemoryFiles()
                    .file("/r/a/.gitignore", "*.tmp\n")
                    .file("/r/a/x.tmp", "")
                    .file("/r/b/x.tmp", "")
            assertEquals(listOf("a/.gitignore", "b/x.tmp"), files.walk())
        }

    @Test
    fun aNegationReincludesAFileAndTheLastMatchingLineWins() =
        runTest {
            val files =
                MemoryFiles()
                    .file("/r/.gitignore", "*.log\n!keep.log\n")
                    .file("/r/drop.log", "")
                    .file("/r/keep.log", "")
            assertEquals(listOf(".gitignore", "keep.log"), files.walk())
        }

    @Test
    fun aNestedNegationOverridesAParentIgnore() =
        runTest {
            val files =
                MemoryFiles()
                    .file("/r/.gitignore", "*.log\n")
                    .file("/r/sub/.gitignore", "!wanted.log\n")
                    .file("/r/sub/wanted.log", "")
                    .file("/r/sub/other.log", "")
            assertEquals(listOf(".gitignore", "sub/.gitignore", "sub/wanted.log"), files.walk())
        }

    @Test
    fun aNegationCannotReachIntoAnIgnoredDirectory() =
        runTest {
            val files =
                MemoryFiles()
                    .file("/r/.gitignore", "build/\n!build/keep.txt\n")
                    .file("/r/build/keep.txt", "")
            assertEquals(listOf(".gitignore"), files.walk())
        }

    @Test
    fun aTrailingSlashMatchesDirectoriesOnly() =
        runTest {
            val files =
                MemoryFiles()
                    .file("/r/.gitignore", "out/\n")
                    .file("/r/out/x", "")
                    .file("/r/src/out", "a file named out")
            assertEquals(listOf(".gitignore", "src/out"), files.walk())
        }

    @Test
    fun aLeadingOrInnerSlashAnchorsToTheIgnoreFilesDirectory() =
        runTest {
            val files =
                MemoryFiles()
                    .file("/r/.gitignore", "/top.txt\ndocs/gen\n")
                    .file("/r/top.txt", "")
                    .file("/r/sub/top.txt", "")
                    .file("/r/docs/gen", "")
                    .file("/r/sub/docs/gen", "")
            assertEquals(listOf(".gitignore", "sub/docs/gen", "sub/top.txt"), files.walk())
        }

    @Test
    fun aStarDoesNotCrossASlash() =
        runTest {
            val files =
                MemoryFiles()
                    .file("/r/.gitignore", "src/*.rs\n")
                    .file("/r/src/a.rs", "")
                    .file("/r/src/deep/b.rs", "")
            assertEquals(listOf(".gitignore", "src/deep/b.rs"), files.walk())
        }

    @Test
    fun doubleStarSpansDirectories() =
        runTest {
            val files =
                MemoryFiles()
                    .file("/r/.gitignore", "**/cache/**\na/**/z.txt\n")
                    .file("/r/x/cache/one", "")
                    .file("/r/cache/two/three", "")
                    .file("/r/a/z.txt", "")
                    .file("/r/a/b/c/z.txt", "")
                    .file("/r/b/z.txt", "")
            assertEquals(listOf(".gitignore", "b/z.txt"), files.walk())
        }

    @Test
    fun commentsBlankLinesAndEscapesAreReadAsGitReadsThem() =
        runTest {
            val files =
                MemoryFiles()
                    .file("/r/.gitignore", "# a comment\n\n\\#hash\n\\!bang\ntrailing.txt   \r\n")
                    .file("/r/#hash", "")
                    .file("/r/!bang", "")
                    .file("/r/trailing.txt", "")
                    .file("/r/# a comment", "")
            assertEquals(listOf("# a comment", ".gitignore"), files.walk())
        }

    @Test
    fun anInvalidLineIsSkippedAndTheRestStillApply() =
        runTest {
            val files =
                MemoryFiles()
                    .file("/r/.gitignore", "[unclosed\n*.log\n")
                    .file("/r/a.log", "")
                    .file("/r/b.txt", "")
            assertEquals(listOf(".gitignore", "b.txt"), files.walk())
        }

    @Test
    fun aDotIgnoreFileIsHonouredAndBeatsGitignore() =
        runTest {
            val files =
                MemoryFiles()
                    .file("/r/.gitignore", "*.gen\n")
                    .file("/r/.ignore", "!kept.gen\nsecret.txt\n")
                    .file("/r/kept.gen", "")
                    .file("/r/other.gen", "")
                    .file("/r/secret.txt", "")
            assertEquals(listOf(".gitignore", ".ignore", "kept.gen"), files.walk())
        }

    @Test
    fun anAncestorsGitignoreAppliesBelowTheSearchRoot() =
        runTest {
            val files =
                MemoryFiles()
                    .file("/w/.gitignore", "sub/skip.txt\n*.log\n")
                    .file("/w/sub/skip.txt", "")
                    .file("/w/sub/x.log", "")
                    .file("/w/sub/keep.txt", "")
            assertEquals(listOf("keep.txt"), files.walk("/w/sub", "/w"))
        }

    @Test
    fun aGitignoreAboveANestedRepositoryStopsApplyingInsideIt() =
        runTest {
            val files =
                MemoryFiles()
                    .file("/r/.gitignore", "*.log\n")
                    .file("/r/.ignore", "*.tmp\n")
                    .dir("/r/inner/.git")
                    .file("/r/inner/a.log", "")
                    .file("/r/inner/a.tmp", "")
                    .file("/r/b.log", "")
            assertEquals(listOf(".gitignore", ".ignore", "inner/a.log"), files.walk())
        }

    @Test
    fun repeatedDoubleStarsDoNotBacktrackExponentially() {
        val pattern = IgnorePattern.parse("a" + "/**".repeat(12) + "/z")
        val path = List(24) { "a" }
        val elapsed =
            measureTime {
                assertFalse(pattern!!.matches(path, directory = false))
            }
        assertTrue(elapsed < 500.milliseconds, "expected linear match, took $elapsed")
    }
}
