package cox.sandbox.testkit

/** One entry of a [FakeTree], a test double's file. */
public sealed interface FakeNode {
    /** A directory. */
    public data object Dir : FakeNode

    /** A regular file. */
    public class File(
        /** The contents. */
        public val bytes: ByteArray,
    ) : FakeNode

    /** A symbolic link (or, on the Windows style, a junction or a short-name alias). */
    public data class Link(
        /** Where it points: absolute, or relative to the link's directory. */
        public val target: String,
    ) : FakeNode
}

/** What a lookup in a [FakeTree] found, with the errors a real `open` would give. */
public sealed interface FakeLookup {
    /** The entry, at its real path. */
    public data class Found(
        /** The path with every symlink before the entry resolved. */
        public val real: String,
        /** The entry itself. */
        public val node: FakeNode,
    ) : FakeLookup

    /** `ENOENT`. */
    public data object Missing : FakeLookup

    /** `ENOTDIR`: a component before the last is a file. */
    public data object NotDirectory : FakeLookup

    /** `ELOOP`: too many symlinks. */
    public data object Loop : FakeLookup
}
