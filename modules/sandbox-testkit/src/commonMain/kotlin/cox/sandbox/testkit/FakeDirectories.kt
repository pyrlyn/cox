package cox.sandbox.testkit

import cox.protocol.ToolError
import cox.protocol.ToolException
import cox.sandbox.EntryKind
import cox.sandbox.checkInsideRoots
import cox.sandbox.confined

/**
 * The real path of the directory at [at], opened as the platform opens one: a symlink at the leaf is refused as
 * [ToolError.Confined] naming [path], a file there or in the way is [ToolError.Io], and a missing one is null.
 */
internal fun FakeTree.directoryOrNull(
    roots: List<String>,
    path: String,
    at: String,
): String? =
    when (val hit = lookup(at, followLast = false)) {
        is FakeLookup.Found -> {
            when (hit.node) {
                FakeNode.Dir -> hit.real
                is FakeNode.Link -> throw ToolException(confined(style, path, roots))
                is FakeNode.File -> throw ToolException(ToolError.Io)
            }
        }

        FakeLookup.Missing -> {
            null
        }

        FakeLookup.Loop -> {
            throw ToolException(confined(style, path, roots))
        }

        FakeLookup.NotDirectory -> {
            throw ToolException(ToolError.Io)
        }
    }

/** The real path of the existing directory [dir], checked against the canonical [roots]; missing is NotFound. */
internal fun FakeTree.existingDirectory(
    roots: List<String>,
    path: String,
    dir: String,
): String {
    val real = directoryOrNull(roots, path, dir) ?: throw ToolException(ToolError.NotFound)
    checkInsideRoots(this, real, roots)
    return real
}

/** What the entry itself is; a link is never followed to say more. */
internal val FakeNode.kind: EntryKind
    get() =
        when (this) {
            FakeNode.Dir -> EntryKind.DIRECTORY
            is FakeNode.File -> EntryKind.FILE
            is FakeNode.Link -> EntryKind.SYMLINK
        }

/** The size `lstat` would report: a file's bytes, a link's target length, nothing for a directory. */
internal val FakeNode.size: Long
    get() =
        when (this) {
            FakeNode.Dir -> 0L
            is FakeNode.File -> bytes.size.toLong()
            is FakeNode.Link -> target.encodeToByteArray().size.toLong()
        }
