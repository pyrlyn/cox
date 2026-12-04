package cox.tools

import cox.protocol.Before
import cox.protocol.Change
import cox.protocol.PreImage
import cox.protocol.ToolError
import cox.protocol.ToolException
import cox.sandbox.PosixConfinedFiles
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.toKString
import kotlinx.coroutines.test.runTest
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.readByteArray
import kotlinx.io.writeString
import platform.posix.getenv
import platform.posix.getpid
import process.Command
import process.runBounded
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

private val PROMPT = 30.seconds
private const val OUTPUT = 1_000_000L

private fun haveGit(): Boolean =
    try {
        Command("git", listOf("--version")).runBounded(PROMPT, OUTPUT).status.success
    } catch (_: process.ProcessException) {
        false
    }

private fun bytes(text: String): Before = Before.Bytes(text.encodeToByteArray())

/**
 * Snapshots, diffs, pre-images and restores through real git and the real confined file access. The workspace
 * lives under `$HOME`, whose path is already canonical, as confinement wants it; a test skips when git is missing.
 */
@OptIn(ExperimentalForeignApi::class)
class GitCheckpointerTest {
    private val base = "${getenv("HOME")?.toKString()}/.cox-git-test-${getpid()}-${counter++}"
    private val root = "$base/ws"
    private val checkpointer = GitCheckpointer("$base/home", PosixConfinedFiles)

    init {
        SystemFileSystem.createDirectories(Path(root, "src"))
        write("src/a.rs", "one\n")
        write(".gitignore", "target/\n")
    }

    @AfterTest
    fun removeBase() {
        Command("rm", listOf("-rf", base)).runBounded(PROMPT, OUTPUT)
    }

    private fun write(
        path: String,
        text: String,
    ) {
        val file = Path(root, path)
        file.parent?.let { SystemFileSystem.createDirectories(it) }
        SystemFileSystem.sink(file).buffered().use { it.writeString(text) }
    }

    private fun read(path: String): String =
        SystemFileSystem.source(Path(root, path)).buffered().use {
            it.readByteArray().decodeToString()
        }

    private fun exists(path: String): Boolean = SystemFileSystem.exists(Path(root, path))

    private fun gitHere(vararg args: String): Boolean =
        Command("git", args.toList())
            .currentDir(root)
            .runBounded(PROMPT, OUTPUT)
            .status.success

    @Test
    fun aDiffReportsModifiedDeletedAndCreatedFilesWithTheirPreImages() =
        runTest {
            if (!haveGit()) return@runTest
            write("gone.txt", "bye\n")
            val roots = listOf(root)
            val before = checkpointer.snapshot(roots)
            assertEquals(emptyList(), checkpointer.changes(before, before))

            write("src/a.rs", "two\n")
            SystemFileSystem.delete(Path(root, "gone.txt"))
            write("made.txt", "hi\n")
            write("target/out.o", "ignored")
            val after = checkpointer.snapshot(roots)

            assertEquals(
                listOf(
                    Change("$root/gone.txt", deleted = true, before = bytes("bye\n")),
                    Change("$root/made.txt", deleted = false, before = Before.Absent),
                    Change("$root/src/a.rs", deleted = false, before = bytes("one\n")),
                ),
                checkpointer.changes(before, after),
            )
            // The private repository never touched the workspace.
            assertFalse(exists(".git"))
        }

    @Test
    fun aSnapshotReusesTheRealRepositorysObjects() =
        runTest {
            if (!haveGit()) return@runTest
            assertTrue(gitHere("init", "-q"))
            assertTrue(gitHere("add", "-A"))
            val snap = checkpointer.snapshot(listOf(root))
            assertEquals(1, snap.trees.size)
            // `src/a.rs` is a blob of the real repository already, so the private store holds only the trees it wrote.
            val objects = Path(checkpointer.gitDir(root), "objects")
            val stored =
                SystemFileSystem
                    .list(objects)
                    .filter { it.name.length == 2 }
                    .sumOf { SystemFileSystem.list(it).size }
            assertTrue(stored <= MOST_TREES, "expected only tree objects, found $stored")
        }

    @Test
    fun aDiffOfSnapshotsOverDifferentRootsIsRefused() =
        runTest {
            if (!haveGit()) return@runTest
            val other = "$base/other"
            SystemFileSystem.createDirectories(Path(other))
            val one = checkpointer.snapshot(listOf(root))
            val two = checkpointer.snapshot(listOf(root, other))
            val swapped = checkpointer.snapshot(listOf(other))

            val mismatch = assertFailsWith<ToolException> { checkpointer.changes(one, two) }
            assertEquals(ToolError.RootsMismatch(listOf(root), listOf(root, other)), mismatch.error)
            assertFailsWith<ToolException> { checkpointer.changes(one, swapped) }
        }

    @Test
    fun preImagesAreConfinedAndReadFromTheNamedPaths() =
        runTest {
            val got = checkpointer.preimages(listOf(root), root, listOf("src/a.rs", "new.rs", "../escape"))
            assertEquals(
                listOf(PreImage("$root/src/a.rs", bytes("one\n")), PreImage("$root/new.rs", Before.Absent)),
                got,
            )
        }

    @Test
    fun aRestoreWritesBytesBackAndRemovesCreatedFiles() =
        runTest {
            val roots = listOf(root)
            checkpointer.restore(roots, root, "$root/src/a.rs", "zero\n".encodeToByteArray())
            assertEquals("zero\n", read("src/a.rs"))
            checkpointer.restore(roots, root, "$root/.gitignore", null)
            assertFalse(exists(".gitignore"))
            // Removing twice is fine; escaping the root is not.
            checkpointer.restore(roots, root, "$root/.gitignore", null)
            assertFailsWith<ToolException> {
                checkpointer.restore(
                    roots,
                    root,
                    "$root/../escape",
                    "x".encodeToByteArray(),
                )
            }
        }

    private companion object {
        /** A tree per directory: the root, `src` and one spare. */
        const val MOST_TREES = 3
        var counter = 0
    }
}
