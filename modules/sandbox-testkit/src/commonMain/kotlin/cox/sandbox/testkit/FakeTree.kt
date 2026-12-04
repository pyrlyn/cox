package cox.sandbox.testkit

import cox.sandbox.PathProbe
import cox.sandbox.PathStyle

/**
 * A test double: an in-memory filesystem of directories, files and symlinks that answers [PathProbe] the way the
 * kernel would. Paths resolve component by component like `realpath(3)`, so `..` after a symlink goes to the
 * parent of its target, and the symlink-escape tests mean what they say. Only absolute paths exist in it. The
 * Windows style looks names up with ASCII case folding and answers with the spelling the entry was created with.
 */
public class FakeTree private constructor(
    private val entries: FakeEntries,
    homeDir: String?,
) : PathProbe by FakeTreeProbe(entries, homeDir) {
    /** An empty tree spelling paths in [style]; `~` expands to [homeDir], and is an error when it is null. */
    public constructor(style: PathStyle = PathStyle.POSIX, homeDir: String? = null) : this(FakeEntries(style), homeDir)

    /** `mkdir -p`. */
    public fun dir(path: String): FakeTree = apply { entries.dir(path) }

    /** A file holding [text], its directories created. */
    public fun file(
        path: String,
        text: String,
    ): FakeTree = put(path, FakeNode.File(text.encodeToByteArray()))

    /** A symlink at [path] pointing at [target], absolute or relative to the link's directory. */
    public fun link(
        path: String,
        target: String,
    ): FakeTree = put(path, FakeNode.Link(target))

    /** Creates or replaces the entry at [path] without following a symlink there; its directories are created. */
    public fun put(
        path: String,
        node: FakeNode,
    ): FakeTree = apply { entries.put(path, node) }

    /** `rm -r` without following a symlink at [path]. */
    public fun remove(path: String) {
        entries.remove(path)
    }

    /** `rename(2)`: [from] and everything under it moves to [to], replacing what was there. */
    public fun rename(
        from: String,
        to: String,
    ) {
        entries.rename(from, to)
    }

    /** The names directly inside the directory at the literal path [dir], sorted. */
    public fun list(dir: String): List<String> = entries.list(dir)

    /** Resolves [path] like `open(2)`; a symlink at the last component is followed only when [followLast]. */
    public fun lookup(
        path: String,
        followLast: Boolean,
    ): FakeLookup = FakeWalk(entries, path, followLast).run()

    /**
     * Sets the modification time of the entry at exactly [path], a symlink there not followed. Without it every entry
     * made or replaced takes the next tick of a counter, so creation order is modification order.
     */
    public fun touch(
        path: String,
        modifiedNanos: Long,
    ): FakeTree = apply { entries.touch(path, modifiedNanos) }

    /** The entry at exactly this spelling, symlinks not followed anywhere. */
    internal fun entryAt(path: String): FakeEntry? = entries.at(path)
}

/** The [PathProbe] answers of a [FakeTree], kept apart so the tree's own surface stays the builder. */
private class FakeTreeProbe(
    private val entries: FakeEntries,
    private val homeDir: String?,
) : PathProbe {
    override val style: PathStyle = entries.style

    private fun found(path: String): FakeLookup.Found? =
        FakeWalk(entries, path, followLast = true).run() as? FakeLookup.Found

    override fun canonicalize(path: String): String? = found(path)?.real

    override fun exists(path: String): Boolean = found(path) != null

    override fun isDirectory(path: String): Boolean = found(path)?.node == FakeNode.Dir

    override fun home(): String? = homeDir
}
