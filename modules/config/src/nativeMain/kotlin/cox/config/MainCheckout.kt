package cox.config

import fs.bytesIfExists
import kotlinx.io.IOException
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem

private const val GITDIR = "gitdir:"
private const val COMMONDIR = "commondir"

/**
 * The main checkout of the repository [start] is in, which every linked worktree of it shares, by its canonical path;
 * `null` outside a checkout. A worktree's `.git` is a file naming its own git folder, whose `commondir` leads to the
 * main checkout's `.git`: reading those two files gives what `git rev-parse --git-common-dir` gives without starting
 * a process. A `.git` file with no `commondir` (a submodule, a separate git folder) is a checkout of its own.
 */
public fun findMainCheckout(start: Path): Path? =
    findGitRoot(start)?.let { root -> gitDirOf(root)?.let(::commonDirOf)?.let(::canonical)?.parent ?: root }

/** The git folder a `.git` file names; `null` when `.git` is the folder itself or names nothing. */
private fun gitDirOf(root: Path): Path? {
    val dotGit = Path(root, GIT)
    if (SystemFileSystem.metadataOrNull(dotGit)?.isRegularFile != true) return null
    return firstLine(dotGit)
        ?.takeIf { it.startsWith(GITDIR) }
        ?.removePrefix(GITDIR)
        ?.trim()
        ?.let { under(root, it) }
}

private fun commonDirOf(gitDir: Path): Path? = firstLine(Path(gitDir, COMMONDIR))?.let { under(gitDir, it) }

private fun under(
    base: Path,
    path: String,
): Path? = path.takeIf { it.isNotEmpty() }?.let { if (Path(it).isAbsolute) Path(it) else Path(base, it) }

// Another tool's file: one that cannot be read counts as missing, and the checkout stays its own project.
private fun firstLine(path: Path): String? =
    try {
        bytesIfExists(path)
            ?.decodeToString()
            ?.lineSequence()
            ?.firstOrNull()
            ?.trim()
    } catch (_: IOException) {
        null
    }
