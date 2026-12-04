package cox.tools

import cox.protocol.Archive
import cox.protocol.ToolCx
import cox.protocol.Workspace
import cox.sandbox.testkit.FakeConfinedFiles
import cox.sandbox.testkit.FakeLookup
import cox.sandbox.testkit.FakeNode
import cox.sandbox.testkit.FakeTree

internal const val ROOT = "/work/root"
internal const val OUTSIDE = "/work/outside"
internal const val SECRET = "secret"

/** The text of the file at exactly [path], a symlink there not followed; `null` when no file is there. */
internal fun FakeTree.text(path: String): String? {
    val found = lookup(path, followLast = false) as? FakeLookup.Found
    return (found?.node as? FakeNode.File)?.bytes?.decodeToString()
}

/**
 * The symlink-swap window: a workspace root, a sibling directory outside it holding a secret, and the swaps an
 * attacker makes after a path passed the check. Shared by the file tools so each proves the same refusal.
 */
internal class Swap {
    val tree: FakeTree = FakeTree().dir(ROOT).file("$OUTSIDE/secret.txt", SECRET)
    val files: FakeConfinedFiles = FakeConfinedFiles(tree)

    fun cx(archive: Archive = MapArchive()): ToolCx = testCx(archive, Workspace(cwd = ROOT, roots = listOf(ROOT)))

    /** The path [input] is confined to, as the tool would get it before the swap. */
    fun confined(input: String): String = files.confine(listOf(ROOT), ROOT, input)

    fun file(
        rel: String,
        content: String,
    ): String = "$ROOT/$rel".also { tree.file(it, content) }

    /** Replaces the file [rel] with a symlink to the outside secret. */
    fun swapLeaf(rel: String) {
        tree.remove("$ROOT/$rel")
        tree.link("$ROOT/$rel", "$OUTSIDE/secret.txt")
    }

    /** Replaces the directory [rel] with a symlink to the outside directory. */
    fun swapParent(rel: String) {
        tree.rename("$ROOT/$rel", "$ROOT/$rel.moved")
        tree.link("$ROOT/$rel", OUTSIDE)
    }

    /** Plants a symlink to the outside directory where the directory [rel], not created yet, would go. */
    fun plantParent(rel: String) {
        tree.link("$ROOT/$rel", OUTSIDE)
    }

    fun outsideSecret(): String? = tree.text("$OUTSIDE/secret.txt")
}
