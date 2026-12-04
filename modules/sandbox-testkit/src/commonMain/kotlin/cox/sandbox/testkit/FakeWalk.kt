package cox.sandbox.testkit

import cox.sandbox.components
import cox.sandbox.isAbsolute
import cox.sandbox.join
import cox.sandbox.parent
import cox.sandbox.render
import cox.sandbox.rootLength

/** Linux gives up after 40 symlinks; the exact number does not matter, only that a loop ends. */
private const val MAX_HOPS = 40

/** One path resolution in a [FakeTree], component by component, as the kernel walks it. */
internal class FakeWalk(
    private val entries: FakeEntries,
    path: String,
    private val followLast: Boolean,
) {
    private val style = entries.style
    private val queue = ArrayDeque<String>()
    private var current: String
    private var hops = 0
    private val absolute = style.isAbsolute(path)

    init {
        val parts = style.components(path)
        val root = style.rootLength(parts)
        current = style.render(parts.take(root))
        queue.addAll(parts.drop(root))
    }

    fun run(): FakeLookup {
        var result: FakeLookup? = if (absolute) null else FakeLookup.Missing
        while (result == null) result = step()
        return result
    }

    private fun step(): FakeLookup? {
        if (queue.isEmpty()) {
            return entries.at(current)?.let { (real, node) -> FakeLookup.Found(real, node) } ?: FakeLookup.Missing
        }
        return when (val name = queue.removeFirst()) {
            "." -> {
                null
            }

            ".." -> {
                current = style.parent(current) ?: current
                null
            }

            else -> {
                enter(name)
            }
        }
    }

    private fun enter(name: String): FakeLookup? {
        val (real, node) = entries.at(style.join(current, name)) ?: return FakeLookup.Missing
        val last = queue.isEmpty()
        return when (node) {
            is FakeNode.Link -> {
                if (last && !followLast) FakeLookup.Found(real, node) else follow(node.target)
            }

            FakeNode.Dir -> {
                current = real
                null
            }

            is FakeNode.File -> {
                if (last) FakeLookup.Found(real, node) else FakeLookup.NotDirectory
            }
        }
    }

    private fun follow(target: String): FakeLookup? {
        hops++
        if (hops > MAX_HOPS) return FakeLookup.Loop
        val parts = style.components(target)
        val root = style.rootLength(parts)
        if (root > 0) current = style.render(parts.take(root))
        queue.addAll(0, parts.drop(root))
        return null
    }
}
