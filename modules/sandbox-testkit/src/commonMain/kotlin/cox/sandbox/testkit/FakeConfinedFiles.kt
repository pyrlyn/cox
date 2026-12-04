package cox.sandbox.testkit

import cox.protocol.ToolError
import cox.protocol.ToolException
import cox.sandbox.ConfinedFiles
import cox.sandbox.DirEntry
import cox.sandbox.FileInfo
import cox.sandbox.StagedWrite
import cox.sandbox.checkInsideRoots
import cox.sandbox.confine
import cox.sandbox.confined
import cox.sandbox.fileName
import cox.sandbox.isAbsolute
import cox.sandbox.join
import cox.sandbox.parent
import cox.sandbox.tempName

/** No real process: a fixed id keeps temp names readable in assertions. */
private const val FAKE_PID = 4242L

/**
 * A test double: [ConfinedFiles] over a [FakeTree], refusing what the descriptor-based platform code refuses. A
 * symlink at the leaf of a read, or at the parent directory of a write, is `Confined`; the real path reached must lie
 * inside the canonical roots; a write creates missing directories only after the deepest existing one is checked;
 * remove, list and info check an existing directory and create nothing. Temp names use pid 4242 and a counter from 0
 * as the clock; modification times come from the [FakeTree].
 */
public class FakeConfinedFiles(
    private val tree: FakeTree,
) : ConfinedFiles {
    private var stamp = 0L

    override fun confine(
        roots: List<String>,
        cwd: String,
        input: String,
    ): String = confine(tree, roots, cwd, input)

    override suspend fun read(
        roots: List<String>,
        path: String,
    ): ByteArray {
        val found =
            when (val hit = tree.lookup(path, followLast = false)) {
                is FakeLookup.Found -> hit
                FakeLookup.Missing -> throw ToolException(ToolError.NotFound)
                FakeLookup.Loop -> throw ToolException(confined(tree.style, path, roots))
                FakeLookup.NotDirectory -> throw ToolException(ToolError.Io)
            }
        if (found.node is FakeNode.Link) throw ToolException(confined(tree.style, path, roots))
        checkInsideRoots(tree, found.real, roots)
        val file = found.node as? FakeNode.File ?: throw ToolException(ToolError.Io)
        return file.bytes.copyOf()
    }

    override suspend fun stage(
        roots: List<String>,
        path: String,
        bytes: ByteArray,
    ): StagedWrite {
        val (parent, name) = split(roots, path)
        val dir = FakeParent(tree, roots, path).open(parent)
        val temp = tree.style.join(dir, tempName(name, FAKE_PID, stamp++))
        if (tree.entryAt(temp) != null) throw ToolException(ToolError.Io)
        tree.put(temp, FakeNode.File(bytes.copyOf()))
        return FakeStaged(tree, temp, tree.style.join(dir, name))
    }

    override suspend fun remove(
        roots: List<String>,
        path: String,
    ) {
        val target = existingParentEntry(roots, path)
        val entry = tree.entryAt(target) ?: throw ToolException(ToolError.NotFound)
        if (entry.node == FakeNode.Dir) throw ToolException(ToolError.Io)
        tree.remove(target)
    }

    override suspend fun list(
        roots: List<String>,
        path: String,
    ): List<DirEntry> {
        val dir = tree.existingDirectory(roots, path, path)
        return tree.list(dir).mapNotNull { name ->
            tree.entryAt(tree.style.join(dir, name))?.let { DirEntry(name, it.node.kind) }
        }
    }

    override suspend fun info(
        roots: List<String>,
        path: String,
    ): FileInfo {
        val entry = tree.entryAt(existingParentEntry(roots, path)) ?: throw ToolException(ToolError.NotFound)
        return FileInfo(entry.node.kind, entry.node.size, entry.modifiedNanos)
    }

    /** [path] spelled under the real path of its parent, which must exist and lie inside [roots]; nothing is made. */
    private fun existingParentEntry(
        roots: List<String>,
        path: String,
    ): String {
        val (parent, name) = split(roots, path)
        return tree.style.join(tree.existingDirectory(roots, path, parent), name)
    }

    /** The parent directory and the name of [path], which must be absolute and end in a name. */
    private fun split(
        roots: List<String>,
        path: String,
    ): Pair<String, String> {
        val style = tree.style
        val parent = style.parent(path)
        val name = style.fileName(path)
        if (parent == null || name == null || !style.isAbsolute(path)) {
            throw ToolException(confined(style, path, roots))
        }
        return parent to name
    }
}

private class FakeStaged(
    private val tree: FakeTree,
    private val temp: String,
    private val target: String,
) : StagedWrite {
    private var committed = false

    override suspend fun commit() {
        if (tree.entryAt(target)?.node == FakeNode.Dir) throw ToolException(ToolError.Io)
        tree.rename(temp, target)
        committed = true
    }

    override fun close() {
        if (!committed) tree.remove(temp)
    }
}

/** Opens a write's parent directory: the deepest existing one is checked first, then the missing ones are made. */
private class FakeParent(
    private val tree: FakeTree,
    private val roots: List<String>,
    private val path: String,
) {
    private val style = tree.style
    private val missing = mutableListOf<String>()

    fun open(parent: String): String {
        var existing = parent
        var dir: String? = null
        while (dir == null) {
            dir = tree.directoryOrNull(roots, path, existing)
            if (dir == null) {
                missing += style.fileName(existing) ?: throw ToolException(ToolError.Io)
                existing = style.parent(existing) ?: throw ToolException(ToolError.Io)
            }
        }
        checkInsideRoots(tree, dir, roots)
        return missing.asReversed().fold(dir) { at, name -> enter(at, name) }
    }

    // mkdirat, then openat without following: something planted at the new name is refused.
    private fun enter(
        at: String,
        name: String,
    ): String {
        val child = style.join(at, name)
        val hit = tree.lookup(child, followLast = false)
        if (hit == FakeLookup.Missing) tree.dir(child)
        val node = (hit as? FakeLookup.Found)?.node ?: FakeNode.Dir
        if (node != FakeNode.Dir) throw ToolException(confined(style, path, roots))
        return child
    }
}
