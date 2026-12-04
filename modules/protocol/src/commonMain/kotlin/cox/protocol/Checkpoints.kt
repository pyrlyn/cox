package cox.protocol

import org.kotlincrypto.hash.sha2.SHA256

/**
 * What a file held before a call touched it. Three states, not a nullable: a file too large to keep must not be
 * mistaken for one that did not exist, or a rewind would delete it.
 */
public sealed interface Before {
    /** No file at that path. */
    public data object Absent : Before

    /** The full bytes. */
    public class Bytes(
        /** The file's content. */
        public val bytes: ByteArray,
    ) : Before {
        override fun equals(other: Any?): Boolean = other is Bytes && bytes.contentEquals(other.bytes)

        override fun hashCode(): Int = bytes.contentHashCode()

        override fun toString(): String = "Bytes(${bytes.decodeToString()})"
    }

    /** A file over the implementation's size cap; only its existence is kept. */
    public data object TooLarge : Before
}

/** A file's state before a call that names its path. */
public data class PreImage(
    /** The confined absolute path. */
    public val path: String,
    /** What was there. */
    public val before: Before,
)

/** An opaque fingerprint of the workspace roots: one tree id per root, read only by the implementation that made it. */
public data class Snapshot(
    /** `(root, tree id)` pairs in root order. */
    public val trees: List<Pair<String, String>> = emptyList(),
)

/** One file that differs between two snapshots. */
public data class Change(
    /** The confined absolute path. */
    public val path: String,
    /** The file is gone in the later snapshot. */
    public val deleted: Boolean,
    /** What the earlier snapshot held; [Before.Absent] for a created file. */
    public val before: Before,
)

/**
 * Where the loop gets a file's bytes before a call changes it. The tools implement it, since they read files and
 * run programs; the loop only decides when to ask and what to archive. Every failure is a [ToolException].
 */
public interface Checkpointer {
    /**
     * The current bytes of every path in [paths], each confined to [roots] exactly as a tool confines it. A path
     * that fails confinement, or cannot be read as a file, is left out: the tool will refuse it too.
     */
    public suspend fun preimages(
        roots: List<String>,
        cwd: String,
        paths: List<String>,
    ): List<PreImage>

    /** A fingerprint of everything under [roots] that is not ignored. */
    public suspend fun snapshot(roots: List<String>): Snapshot

    /** What differs between two snapshots of the same roots, with the pre-image of every modified or deleted file. */
    public suspend fun changes(
        before: Snapshot,
        after: Snapshot,
    ): List<Change>

    /** Writes a pre-image back, or with `null` removes a file a rewind undoes the creation of; confined first. */
    public suspend fun restore(
        roots: List<String>,
        cwd: String,
        path: String,
        bytes: ByteArray?,
    )
}

/**
 * Puts one hunk of a file's net diff back, as the review surface numbers its hunks. The surface installs it like
 * the [Checkpointer], because the loop does not know how a surface draws a diff. Pure: no file is read or written.
 */
public fun interface HunkReverter {
    /** [now] with hunk [index] of the line diff from [before] put back to [before]'s lines; null without that hunk. */
    public fun revert(
        before: String,
        now: String,
        index: Int,
    ): String?
}

/** The digest a surface shows a file's bytes under and a hunk revert checks them against: SHA-256, in hex. */
public fun contentDigest(bytes: ByteArray): String = SHA256().digest(bytes).toHexString()
