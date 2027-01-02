package cox.tools

import kotlinx.coroutines.test.runTest
import java.io.File
import java.io.IOException
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** [RecentChanges] against the installed git; does nothing where there is none. */
class RecentChangesGitTest {
    private val dir: File = createTempDirectory("cox-recent").toFile()
    private val identity =
        listOf("user.name=t", "user.email=t@example.invalid", "commit.gpgsign=false").flatMap { listOf("-c", it) }

    @AfterTest
    fun removeDir() {
        dir.deleteRecursively()
    }

    private fun git(
        cwd: String,
        args: List<String>,
    ): String? =
        try {
            val process = ProcessBuilder(listOf("git") + args).directory(File(cwd)).redirectErrorStream(false).start()
            val output = process.inputStream.readBytes().decodeToString()
            output.takeIf { process.waitFor() == 0 }
        } catch (_: IOException) {
            null
        }

    private fun write(
        path: String,
        text: String,
    ) = File(dir, path).apply { parentFile.mkdirs() }.writeText(text)

    private fun commit(message: String): String? {
        git(dir.path, listOf("add", "."))
        return git(dir.path, identity + listOf("commit", "-q", "-m", message))
    }

    private suspend fun under(path: String = ""): List<String> =
        RecentChanges { cwd, args -> git(cwd, args) }.under(File(dir, path).path)

    /** Three commits' worth of files, then a rename, an edit and a new file that are not committed. */
    private fun repository(): Boolean {
        if (git(dir.path, listOf("init", "-q")) == null) return false
        listOf("a.rs", "sub/b.rs", "sub/c d.rs", "old.rs").forEach { write(it, "fn a() {}\n") }
        commit("one")
        write("sub/b.rs", "fn b() {}\n")
        return commit("two") != null
    }

    @Test
    fun theOrderIsUncommittedThenNewestCommit() =
        runTest {
            if (!repository()) return@runTest
            assertEquals(listOf("sub/b.rs", "a.rs", "old.rs", "sub/c d.rs"), under())
            assertEquals(listOf("b.rs", "c d.rs"), under("sub"))
            git(dir.path, listOf("mv", "old.rs", "README.md"))
            write("sub/c d.rs", "fn c() {}\n")
            write("new/n.rs", "")
            val expected = listOf("README.md", "sub/c d.rs", "new/n.rs", "sub/b.rs", "a.rs", "old.rs")
            assertEquals(expected, under())
        }

    /** A program that leaves a trace when it runs, and the trace. */
    private fun program(): Pair<String, File> {
        val started = File(dir, ".git/started")
        val program = File(dir, ".git/program").apply { writeText("#!/bin/sh\necho x > '${started.path}'\ncat\n") }
        program.setExecutable(true)
        return program.path to started
    }

    private fun set(vararg setting: String) = git(dir.path, listOf("config") + setting)

    @Test
    fun aProgramTheRepositoryNamesIsNotStarted() =
        runTest {
            if (!repository()) return@runTest
            val (program, started) = program()
            set("core.fsmonitor", program)
            set("log.showSignature", "true")
            set("gpg.program", program)
            assertEquals("sub/b.rs", under().first())
            assertFalse(started.exists())
        }

    @Test
    fun aFilterTheRepositoryNamesIsNotStarted() =
        runTest {
            if (!repository()) return@runTest
            val (program, started) = program()
            write(".git/info/attributes", "a.rs filter=plain\nold.rs filter=a=b\n")
            set("filter.plain.clean", program)
            set("filter.plain.required", "true")
            // Of the same length, so that git has to look at the text.
            write("a.rs", "fn z() {}\n")
            assertEquals("a.rs", under().first())
            assertFalse(started.exists())
            set("filter.a=b.clean", program)
            write("old.rs", "fn z() {}\n")
            assertEquals("sub/b.rs", under().first())
            assertFalse(started.exists())
        }

    @Test
    fun whatAPartialCloneLacksIsNotFetched() =
        runTest {
            if (!repository()) return@runTest
            val (program, started) = program()
            val tree = git(dir.path, listOf("rev-parse", "HEAD~1^{tree}")).orEmpty().trim()
            val lacking = File(dir, ".git/objects/${tree.take(2)}/${tree.drop(2)}")
            lacking.setWritable(true)
            assertTrue(lacking.delete())
            set("core.repositoryFormatVersion", "1")
            set("extensions.partialClone", "origin")
            set("remote.origin.promisor", "true")
            set("remote.origin.url", "ext::$program")
            set("protocol.ext.allow", "always")
            under()
            assertFalse(started.exists())
        }
}
