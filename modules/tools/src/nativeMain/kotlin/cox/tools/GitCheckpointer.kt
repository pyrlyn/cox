package cox.tools

import cox.protocol.Before
import cox.protocol.Change
import cox.protocol.Checkpointer
import cox.protocol.PreImage
import cox.protocol.Snapshot
import cox.protocol.ToolError
import cox.protocol.ToolException
import cox.protocol.contentDigest
import cox.sandbox.ConfinedFiles
import cox.sandbox.EntryKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import kotlinx.io.IOException
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import process.Command
import process.ProcessException
import process.runBounded
import kotlin.time.Duration.Companion.minutes

/** A pre-image over this size is recorded as [Before.TooLarge] instead of archived: a rewind says so, not restores. */
public const val PREIMAGE_LIMIT: Int = 8 * 1024 * 1024

/**
 * Pre-images for rewind: what a file held before a call changed it, including changes a shell command made that no
 * tool named. Lives with the tools rather than the loop because it reads files and runs git.
 *
 * The workspace snapshot is a git tree written from a private repository under `<home>/checkpoints/<root digest>`
 * whose work tree is the workspace root: `git add -A` into that repository's own index (never the user's), then
 * `write-tree`. The private index doubles as the stat cache, so a warm snapshot is one pass of `stat` over the tree;
 * `.gitignore` keeps build output out; and the real repository's objects as an alternate mean unchanged blobs are
 * never copied. A root that is not a git repository works the same way, without the alternate.
 *
 * Files are read and written through [files], so a pre-image is confined exactly as the tool's own path is.
 */
public class GitCheckpointer(
    /** `COX_HOME`; the private repositories live under `<home>/checkpoints`. */
    private val home: String,
    private val files: ConfinedFiles,
) : Checkpointer {
    /** One private repository per root, named by a digest of the root's path. */
    internal fun gitDir(root: String): String =
        "$home/$CHECKPOINTS/${contentDigest(root.encodeToByteArray()).take(DIR_CHARS)}"

    override suspend fun preimages(
        roots: List<String>,
        cwd: String,
        paths: List<String>,
    ): List<PreImage> =
        paths.mapNotNull { input ->
            try {
                val path = files.confine(roots, cwd, input)
                PreImage(path, before(roots, path))
            } catch (_: ToolException) {
                // Outside the roots, a directory or unreadable: the tool fails on it too, and nothing can be restored.
                null
            }
        }

    // What [path] holds now; a missing file is Absent, anything that is not a file is not kept.
    private suspend fun before(
        roots: List<String>,
        path: String,
    ): Before {
        val info =
            try {
                files.info(roots, path)
            } catch (e: ToolException) {
                if (e.error == ToolError.NotFound) return Before.Absent
                throw e
            }
        if (info.kind != EntryKind.FILE) throw ToolException(ToolError.Io)
        return if (info.size > PREIMAGE_LIMIT) Before.TooLarge else sized(files.read(roots, path))
    }

    override suspend fun snapshot(roots: List<String>): Snapshot =
        Snapshot(
            roots.map { root ->
                git(root, "add", "-A", "--ignore-errors", "--", ".")
                root to git(root, "write-tree").decodeToString().trim()
            },
        )

    override suspend fun changes(
        before: Snapshot,
        after: Snapshot,
    ): List<Change> {
        // Trees are paired by position; a pair over different roots would diff unrelated trees and drop the rest.
        val earlier = before.trees.map { it.first }
        val later = after.trees.map { it.first }
        if (earlier != later) throw ToolException(ToolError.RootsMismatch(earlier, later))
        val out = ArrayList<Change>()
        for ((old, new) in before.trees.zip(after.trees)) {
            val root = old.first
            if (old.second == new.second) continue
            val raw = git(root, "diff-tree", "-r", "-z", "--name-status", old.second, new.second)
            // The output is capped; a list cut short would leave changes out without saying so.
            if (raw.size > PREIMAGE_LIMIT) throw ToolException(ToolError.Io)
            for (row in parseNameStatus(raw)) {
                val previous =
                    if (row.code ==
                        ADDED
                    ) {
                        Before.Absent
                    } else {
                        sized(git(root, "cat-file", "blob", "${old.second}:${row.path}"))
                    }
                out += Change("$root/${row.path}", deleted = row.code == DELETED, before = previous)
            }
        }
        return out.sortedBy { it.path }
    }

    override suspend fun restore(
        roots: List<String>,
        cwd: String,
        path: String,
        bytes: ByteArray?,
    ) {
        val confined = files.confine(roots, cwd, path)
        if (bytes != null) {
            files.write(roots, confined, bytes)
            return
        }
        try {
            files.remove(roots, confined)
        } catch (e: ToolException) {
            // Already gone is the state wanted.
            if (e.error != ToolError.NotFound) throw e
        }
    }

    /** Runs git against the private repository with [root] as the work tree, creating the repository first. */
    private suspend fun git(
        root: String,
        vararg args: String,
    ): ByteArray {
        val dir = gitDir(root)
        if (!SystemFileSystem.exists(Path(dir, HEAD))) {
            try {
                SystemFileSystem.createDirectories(Path(dir))
            } catch (_: IOException) {
                throw ToolException(ToolError.Io)
            }
            run(Command(GIT, listOf("init", "-q", "--bare", dir)))
        }
        val command =
            Command(GIT, listOf("--git-dir", dir, "--work-tree", root) + SETTINGS + args)
                .currentDir(root)
                // The user's environment must not redirect the private repository.
                .envRemove("GIT_DIR")
                .envRemove("GIT_WORK_TREE")
                .envRemove("GIT_INDEX_FILE")
                .env("GIT_OPTIONAL_LOCKS", "0")
        realObjects(root)?.let { command.env("GIT_ALTERNATE_OBJECT_DIRECTORIES", it) }
        return run(command)
    }

    /** The workspace's own object directory when the root is a git repository; a linked worktree gives its main one. */
    private suspend fun realObjects(root: String): String? {
        val out =
            try {
                run(
                    Command(
                        GIT,
                        listOf("rev-parse", "--git-path", "objects"),
                    ).currentDir(root).env("GIT_OPTIONAL_LOCKS", "0"),
                )
            } catch (_: ToolException) {
                return null
            }
        val relative = out.decodeToString().trim()
        val path = if (relative.startsWith("/")) relative else "$root/$relative"
        return path.takeIf { SystemFileSystem.metadataOrNull(Path(it))?.isDirectory == true }
    }

    private suspend fun run(command: Command): ByteArray =
        withContext(Dispatchers.IO) {
            val output =
                try {
                    command.runBounded(GIT_TIMEOUT, PREIMAGE_LIMIT.toLong())
                } catch (_: ProcessException) {
                    throw ToolException(ToolError.Io)
                }
            if (!output.status.success) throw ToolException(ToolError.Io)
            output.stdout
        }

    private companion object {
        const val GIT = "git"
        const val CHECKPOINTS = "checkpoints"
        const val HEAD = "HEAD"
        const val ADDED = 'A'
        const val DELETED = 'D'

        /** Sixteen hex digits of the root's digest: as many as the archive's directory names had. */
        const val DIR_CHARS = 16

        /** A snapshot of a large tree takes one cold pass; a minute or two is far past any warm one. */
        val GIT_TIMEOUT = 2.minutes

        val SETTINGS =
            listOf(
                "-c",
                "core.bare=false",
                "-c",
                "core.autocrlf=false",
                "-c",
                "core.fsmonitor=false",
                "-c",
                "core.quotePath=false",
            )

        /** The bytes, or [Before.TooLarge] past the limit: the output cap keeps one byte more, so "past" shows. */
        fun sized(bytes: ByteArray): Before = if (bytes.size > PREIMAGE_LIMIT) Before.TooLarge else Before.Bytes(bytes)
    }
}
