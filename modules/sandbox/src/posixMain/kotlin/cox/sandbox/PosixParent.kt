package cox.sandbox

import cox.protocol.ToolError
import cox.protocol.ToolException
import platform.posix.EEXIST
import platform.posix.ELOOP
import platform.posix.ENOENT
import platform.posix.ENOTDIR
import platform.posix.O_CLOEXEC
import platform.posix.O_DIRECTORY
import platform.posix.O_NOFOLLOW
import platform.posix.O_RDONLY
import platform.posix.errno
import platform.posix.open

/** `0o777`: new directories get what `mkdir -p` would give them, minus the umask. */
private const val DIRECTORY_MODE = 0x1FF

// O_NOFOLLOW only guards the leaf; the real-path check after the open covers the components before it.
private val directoryFlags: Int get() = O_RDONLY or O_DIRECTORY or O_NOFOLLOW or O_CLOEXEC

/**
 * Opens [parent], the directory a write to [path] lands in, creating the components that do not exist yet, and
 * returns its descriptor. The deepest existing ancestor is opened without following a symlink at its leaf and
 * checked against the canonical [roots] before anything is created; each missing component is then made and entered
 * relative to the descriptor in hand, which keeps naming the same directory whatever happens to the path.
 */
internal fun openParent(
    roots: List<String>,
    path: String,
    parent: String,
): Int {
    val missing = mutableListOf<String>()
    val dir = checked(openDeepestExisting(roots, path, parent, missing), roots)
    return missing.asReversed().fold(dir) { at, name -> enterCreated(at, name, path, roots) }
}

/**
 * Opens the directory [dir] that already exists, without following a symlink at its leaf, and returns its descriptor
 * once its real path is checked against the canonical [roots]; unlike [openParent] it never creates anything. A
 * missing directory is [ToolError.NotFound], a symlink there [ToolError.Confined] naming [path], a file there
 * [ToolError.Io].
 */
internal fun openExistingDirectory(
    roots: List<String>,
    path: String,
    dir: String,
): Int {
    val fd = open(dir, directoryFlags)
    if (fd < 0) {
        val code = errno
        throw ToolException(if (code == ENOENT) ToolError.NotFound else parentError(code, dir, path, roots))
    }
    return checked(fd, roots)
}

/** [fd] once what it names is shown to lie inside the canonical [roots]; closed and refused otherwise. */
private fun checked(
    fd: Int,
    roots: List<String>,
): Int {
    closeOnFailure(fd) { checkDescriptorInsideRoots(fd, roots) }
    return fd
}

/** Opens the deepest existing directory of [parent], adding the names below it, deepest first, to [missing]. */
private fun openDeepestExisting(
    roots: List<String>,
    path: String,
    parent: String,
    missing: MutableList<String>,
): Int {
    var existing = parent
    var dir = open(existing, directoryFlags)
    while (dir < 0) {
        val code = errno
        if (code != ENOENT) throw ToolException(parentError(code, existing, path, roots))
        existing = climb(existing, missing)
        dir = open(existing, directoryFlags)
    }
    return dir
}

/** Adds [existing]'s name to [missing] and returns its parent; a path with no name left to climb past is I/O. */
private fun climb(
    existing: String,
    missing: MutableList<String>,
): String {
    val name = PathStyle.POSIX.fileName(existing)
    val up = PathStyle.POSIX.parent(existing)
    if (name == null || up == null) throw ToolException(ToolError.Io)
    missing += name
    return up
}

// A symlink leaf fails as ELOOP, or as ENOTDIR on Linux with O_DIRECTORY; a plain file in the way is also ENOTDIR,
// and that one is an I/O error rather than an escape.
private fun parentError(
    code: Int,
    existing: String,
    path: String,
    roots: List<String>,
): ToolError =
    when {
        code == ELOOP || (code == ENOTDIR && isSymlink(existing)) -> confined(PathStyle.POSIX, path, roots)
        else -> ToolError.Io
    }

/** Makes [name] inside [at] unless it exists, enters it without following a symlink, and closes [at]. */
private fun enterCreated(
    at: Int,
    name: String,
    path: String,
    roots: List<String>,
): Int {
    try {
        if (mkdirAt(at, name, DIRECTORY_MODE) != 0 && errno != EEXIST) throw ToolException(ToolError.Io)
        val next = openAt(at, name, directoryFlags, 0)
        // A symlink planted at the new name fails to open as a directory.
        if (next < 0) {
            val code = errno
            val refused = code == ELOOP || code == ENOTDIR
            throw ToolException(if (refused) confined(PathStyle.POSIX, path, roots) else ToolError.Io)
        }
        return next
    } finally {
        closeDescriptor(at)
    }
}
