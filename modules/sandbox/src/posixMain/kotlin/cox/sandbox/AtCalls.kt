package cox.sandbox

// The descriptor-relative calls a confined write is built on. Each one acts on the directory a descriptor names,
// whatever has happened to its path since it was checked. The platform libraries do not offer them alike: Linux has
// none of the libc wrappers (they go through syscall), and macOS has every one but openat. Each behaves like the
// call it is named after: the result, -1 with errno set on failure.

/**
 * The kernel's name for what descriptor [fd] refers to now (Linux `/proc/self/fd`, macOS `F_GETPATH`), or null when
 * it cannot say. This is what shows an open did not leave the roots through a swapped parent directory.
 */
internal expect fun openedPath(fd: Int): String?

/** `openat(2)`: [name] opened relative to the directory [dir], with [flags] and, when it creates, [mode]. */
internal expect fun openAt(
    dir: Int,
    name: String,
    flags: Int,
    mode: Int,
): Int

/** `mkdirat(2)`: the directory [name] made inside [dir] with [mode], minus the umask. */
internal expect fun mkdirAt(
    dir: Int,
    name: String,
    mode: Int,
): Int

/** `renameat(2)` within one directory: [from] inside [dir] renamed over [to] inside it. */
internal expect fun renameAt(
    dir: Int,
    from: String,
    to: String,
): Int

internal const val NANOS_PER_SECOND: Long = 1_000_000_000L

/**
 * `fstatat(2)` with `AT_SYMLINK_NOFOLLOW`: the entry [name] inside [dir] itself, a symlink not followed and nothing
 * opened, or null with errno set.
 */
internal expect fun statAt(
    dir: Int,
    name: String,
): FileInfo?

/** `unlinkat(2)` of the non-directory [name] inside [dir]. */
internal expect fun unlinkAt(
    dir: Int,
    name: String,
): Int
