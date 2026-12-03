package cox.sandbox

import cox.protocol.ToolError

/**
 * The file side of the trust boundary, as a file tool calls it. [confine] returns a path and the open comes later;
 * anything that swaps a component for a symlink in between would redirect the open outside every root, so reads and
 * writes go through here instead of a plain open. Every failure is a `ToolException`.
 */
public interface ConfinedFiles {
    /** [confine] over this filesystem: the one check a path from the model passes before any other call here. */
    public fun confine(
        roots: List<String>,
        cwd: String,
        input: String,
    ): String

    /**
     * The whole file at [path], a result of [confine]. The leaf is opened without following a symlink and the
     * opened file's real path must lie inside the canonical [roots], so a leaf or parent swapped for a symlink since
     * [confine] is [ToolError.Confined]. A missing file is [ToolError.NotFound]; anything else is [ToolError.Io].
     */
    public suspend fun read(
        roots: List<String>,
        path: String,
    ): ByteArray

    /**
     * Writes [bytes] at [path] atomically: a sibling temp file, then a rename over the target, so a crash never
     * leaves a half-written file. Missing parent directories are created. A parent that resolves outside [roots] is
     * [ToolError.Confined] with nothing created or written there; a symlink at the leaf is replaced, not followed.
     */
    public suspend fun write(
        roots: List<String>,
        path: String,
        bytes: ByteArray,
    ) {
        stage(roots, path, bytes).use { it.commit() }
    }

    /**
     * The first half of [write]: [bytes] in a fresh sibling temp file of [path], not yet in place, so several files
     * can be written all or nothing. The parent directory is checked once and every later step is relative to it.
     */
    public suspend fun stage(
        roots: List<String>,
        path: String,
        bytes: ByteArray,
    ): StagedWrite
}

/** A temp file written next to its target. Closing it without [commit] removes the temp file. */
public interface StagedWrite : AutoCloseable {
    /** Renames the temp file over the target, inside the directory checked when it was staged. */
    public suspend fun commit()

    /** Removes the temp file unless [commit] already put it in place. */
    override fun close()
}

private const val UNNAMED = "cox-write"

/**
 * The sibling temp name for a file called [name]: a dotfile no other writer picks, made from the process id and the
 * clock and opened exclusively, so a collision fails instead of overwriting. A [name] that is not valid text (null)
 * falls back to a fixed stem.
 */
public fun tempName(
    name: String?,
    pid: Long,
    nanos: Long,
): String = ".${name ?: UNNAMED}.cox-tmp-$pid-$nanos"
