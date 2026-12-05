package cox.pluginhost

import cox.protocol.contentDigest
import fs.EntryKind
import fs.FsException
import fs.TempDir
import fs.createDirAll
import fs.createNew
import fs.entryKind
import fs.joinPath
import fs.listDir
import fs.modifiedAgo
import fs.removeAny
import fs.removeEmptyDir
import fs.removeFile
import fs.walk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import kotlinx.io.files.Path
import process.Command
import process.ProcessException
import process.runBounded
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

// Fetching what `cox plugin install` takes from outside the machine (the archive's `plugin_fetch.rs`, P53). Every
// rule about an untrusted fetched tree is here: the hash is checked before a byte is unpacked, no entry may be a link
// or leave staging, nothing in the tree runs, and staging is removed on every exit. What the tree holds is then
// installed by the same `loadManifest`, `stagePackage` and grant check as a local folder.

private const val STAGING = ".staging"
private const val GIT = "git"
private const val TAR = "tar"
private const val MIB = 1024L * 1024

/** The longest archive downloaded: a plugin is a manifest and a WebAssembly module, a few megabytes at most. */
public const val MAX_ARCHIVE_BYTES: Long = 64 * MIB

private const val OUTPUT_CAP = 8 * MIB

private const val STALE_HOURS = 24
private const val GIT_MINUTES = 5
private const val TAR_MINUTES = 2

// A staging entry older than this was left by an install that crashed: nothing else writes under `.staging/`.
private val STALE = STALE_HOURS.hours
private val GIT_TIMEOUT = GIT_MINUTES.minutes
private val TAR_TIMEOUT = TAR_MINUTES.minutes

/**
 * One install's private directory under `<coxHome>/plugins/.staging/`, removed on [close] whatever the install did; a
 * crash's leftover is swept by the next one. Discovery skips it: no valid plugin id starts with a dot.
 */
public class Staging private constructor(
    private val temp: TempDir,
    private val root: String,
) : AutoCloseable {
    /** The directory this install may write in. */
    public val path: String get() = temp.path.toString()

    override fun close() {
        temp.close()
        try {
            removeEmptyDir(Path(root))
        } catch (_: FsException) {
            // Another install is staging, or the folder is already gone: either way it is not this one's to remove.
        }
    }

    public companion object {
        /** @throws kotlinx.io.IOException when the directory cannot be made. */
        public fun create(coxHome: String): Staging {
            val root = joinPath(pluginsRoot(coxHome), STAGING)
            createDirAll(root)
            sweep(root)
            return Staging(TempDir.createIn(root, ""), root.toString())
        }

        private fun sweep(root: Path) {
            try {
                for (name in listDir(root)) {
                    val entry = joinPath(root, name)
                    if (modifiedAgo(entry) > STALE) removeAny(entry)
                }
            } catch (_: FsException) {
                // A sweep that fails leaves the leftovers for the next install; it must not stop this one.
            }
        }
    }
}

/** The real [CommandRunner]: the program found on `PATH`, no stdin, a deadline after which its tree is killed. */
public object SystemCommands : CommandRunner {
    override suspend fun run(call: Invocation): Completed =
        withContext(Dispatchers.IO) {
            val command = Command(call.program, call.args).currentDir(call.dir)
            call.env.forEach { (key, value) -> command.env(key, value) }
            call.unset.forEach(command::envRemove)
            val timeout = if (call.program == GIT) GIT_TIMEOUT else TAR_TIMEOUT
            try {
                val output = command.runBounded(timeout, OUTPUT_CAP)
                Completed(output.status.success, output.stdout.decodeToString(), output.stderr.decodeToString())
            } catch (failed: ProcessException) {
                throw SourceRefused("${call.program} did not run: ${failed.detail}", failed)
            }
        }
}

/** A fetched tree: its package root inside staging, and the commit a git source resolved to. */
public class Fetched(
    public val root: String,
    public val commit: String?,
)

/**
 * Puts [source]'s package in [staging] and returns where. An archive is downloaded through [downloader] and refused
 * unless its SHA-256 is the pinned one, before anything is unpacked; a git source is cloned through [runner].
 *
 * @throws SourceRefused when the fetch is refused or fails.
 */
public suspend fun fetchSource(
    staging: Staging,
    source: InstallSource,
    runner: CommandRunner,
    downloader: ArchiveDownloader,
): Fetched =
    when (source) {
        is InstallSource.Archive -> Fetched(fetchArchive(staging, source, runner, downloader), null)
        is InstallSource.Git -> cloneGit(staging, source, runner)
        is InstallSource.Folder -> refuse("a folder is installed in place, not fetched")
    }

private suspend fun fetchArchive(
    staging: Staging,
    source: InstallSource.Archive,
    runner: CommandRunner,
    downloader: ArchiveDownloader,
): String {
    val bytes = downloader.download(source.url, MAX_ARCHIVE_BYTES)
    val got = contentDigest(bytes)
    if (got != source.sha256) {
        refuse("sha256 mismatch for ${source.url}: expected ${source.sha256}, got $got; nothing was unpacked")
    }
    val archive = joinPath(staging.path, "package.tar")
    createNew(archive, bytes)
    checkEntries(runner, staging.path, archive.toString())
    val tree = joinPath(staging.path, "tree")
    createDirAll(tree)
    // BSD and GNU tar both detect the compression of a file they read, so one call unpacks `.tar.gz` and `.tar`.
    tar(runner, staging.path, "-xf", archive.toString(), "-C", tree.toString())
    removeFile(archive)
    refuseLinks(tree)
    return packageRoot(tree)
}

// Reads the table of contents before extracting: every name stays inside staging, and every entry is a plain file or
// directory, so a link is refused before `tar` could create it.
private suspend fun checkEntries(
    runner: CommandRunner,
    dir: String,
    archive: String,
) {
    for (name in tar(runner, dir, "-tf", archive).lines()) {
        if (name.startsWith('/') || ".." in name.split('/')) {
            refuse("refused: archive entry $name leaves the staging directory")
        }
    }
    // `tar -tv` starts each line with the entry's type: `-` file, `d` directory, `l` symlink, `h` hard link.
    for (line in tar(runner, dir, "-tvf", archive).lines()) {
        if (line.isNotEmpty() && line.first() != '-' && line.first() != 'd') {
            refuse("refused: archive entry is not a plain file or directory: $line")
        }
    }
}

private suspend fun tar(
    runner: CommandRunner,
    dir: String,
    vararg args: String,
): String {
    val done = runner.run(Invocation(TAR, args.toList(), dir))
    if (!done.success) refuse("tar cannot read the archive: ${done.stderr.trim()}")
    return done.stdout
}

/**
 * Clones the git repository at [source]'s URL into [staging], at a tag or a full commit hash: a branch is refused, so
 * `update` never follows a moving target. Returns the package root (`path` inside the clone, `.git` removed) and the
 * commit it resolved to.
 */
private suspend fun cloneGit(
    staging: Staging,
    source: InstallSource.Git,
    runner: CommandRunner,
): Fetched {
    val top = staging.path
    val clone = joinPath(top, "clone")
    val git = GitRun(runner, top)
    val refs = git.run(top, "ls-remote", "--tags", "--heads", "--", source.url)
    val rev = source.rev

    fun names(kind: String): Boolean = refs.lines().any { it.split('\t').getOrNull(1) == "refs/$kind/$rev" }
    val atTag = names("tags")
    when {
        names("heads") -> {
            refuse("--rev $rev names a branch; install from a tag or a commit")
        }

        atTag -> {
            git.run(
                top,
                "clone",
                "--quiet",
                "--depth",
                "1",
                "--no-recurse-submodules",
                "--branch",
                rev,
                "--",
                source.url,
                clone.toString(),
            )
        }

        isCommitHash(rev) -> {
            git.run(top, "init", "--quiet", clone.toString())
            git.run(
                clone.toString(),
                "fetch",
                "--quiet",
                "--depth",
                "1",
                "--no-recurse-submodules",
                "--",
                source.url,
                rev,
            )
            git.run(clone.toString(), "checkout", "--quiet", "--detach", "FETCH_HEAD")
        }

        else -> {
            refuse("--rev $rev is neither a tag of that repository nor a full commit hash")
        }
    }
    val commit = git.run(clone.toString(), "rev-parse", "HEAD").trim()
    removeAny(joinPath(clone, ".git"))
    // Each step of `path` must be a real directory: a symlinked one could point anywhere, whatever its name says.
    var root = clone
    for (part in source.path.split('/').filter { it.isNotEmpty() && it != "." }) {
        root = joinPath(root, part)
        val isDir = entryKind(root) == EntryKind.Dir
        if (!isDir) refuse("--path ${source.path} is not a directory inside the clone")
    }
    refuseLinks(root)
    return Fetched(root.toString(), commit)
}

/**
 * One `git` run, the way `:tools` runs it: `git` on `PATH`, never linked in, no prompt (a private repository fails
 * instead of waiting), and `GIT_CEILING_DIRECTORIES` at `.staging` so git never finds a repository above it and reads
 * its config. The user's own `GIT_DIR` and friends must not redirect it.
 */
private class GitRun(
    private val runner: CommandRunner,
    staging: String,
) {
    private val ceiling = Path(staging).parent?.toString() ?: staging

    suspend fun run(
        dir: String,
        vararg args: String,
    ): String {
        val call =
            Invocation(
                GIT,
                listOf("-c", "core.fsmonitor=false") + args,
                dir,
                env = mapOf("GIT_TERMINAL_PROMPT" to "0", "GIT_CEILING_DIRECTORIES" to ceiling),
                unset = listOf("GIT_DIR", "GIT_WORK_TREE", "GIT_INDEX_FILE"),
            )
        val done = runner.run(call)
        if (!done.success) refuse("git ${args.first()} failed: ${done.stderr.trim()}")
        return done.stdout
    }
}

/** Refuses any symlink or special file under [dir], without following one: the last guard after `tar` or `git`. */
internal fun refuseLinks(dir: Path) {
    for (entry in walk(dir)) {
        if (entry.kind == EntryKind.Symlink || entry.kind == EntryKind.Other) {
            refuse("refused: ${entry.path.name} is a link or a special file")
        }
    }
}

// The package is the tree itself, or its one top-level directory: the usual `<name>-<version>/` layout of a release.
private fun packageRoot(tree: Path): String {
    if (entryKind(joinPath(tree, MANIFEST_FILE)) == EntryKind.File) return tree.toString()
    val only = listDir(tree).singleOrNull()?.let { joinPath(tree, it) }
    if (only != null && entryKind(joinPath(only, MANIFEST_FILE)) == EntryKind.File) return only.toString()
    refuse("the archive has no $MANIFEST_FILE at its top level or in its one top directory")
}
