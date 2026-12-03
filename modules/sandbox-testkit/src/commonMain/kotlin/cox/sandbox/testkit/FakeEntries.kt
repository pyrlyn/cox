package cox.sandbox.testkit

import cox.sandbox.PathStyle
import cox.sandbox.comparisonKey
import cox.sandbox.components
import cox.sandbox.parent
import cox.sandbox.render
import cox.sandbox.rootLength

/** The storage behind a [FakeTree]: entries by literal path, no symlink ever followed. */
internal class FakeEntries(
    val style: PathStyle,
) {
    private class Entry(
        val real: String,
        val node: FakeNode,
    )

    private val entries = mutableMapOf<String, Entry>()

    init {
        if (style == PathStyle.POSIX) dir("/")
    }

    fun dir(path: String) {
        val parts = style.components(path)
        for (end in style.rootLength(parts)..parts.size) {
            val prefix = style.render(parts.take(end))
            val key = style.comparisonKey(prefix)
            if (key !in entries) entries[key] = Entry(prefix, FakeNode.Dir)
        }
    }

    fun put(
        path: String,
        node: FakeNode,
    ) {
        style.parent(path)?.let { dir(it) }
        entries[style.comparisonKey(path)] = Entry(style.render(style.components(path)), node)
    }

    fun remove(path: String) {
        val prefix = style.comparisonKey(path)
        entries.keys.removeAll { it == prefix || it.startsWith("$prefix/") }
    }

    fun rename(
        from: String,
        to: String,
    ) {
        val prefix = style.comparisonKey(from)
        val moved = entries.filterKeys { it == prefix || it.startsWith("$prefix/") }.values
        remove(to)
        remove(from)
        val target = style.render(style.components(to))
        val source = style.render(style.components(from))
        for (entry in moved) put(target + entry.real.removePrefix(source), entry.node)
    }

    fun list(dir: String): List<String> {
        val prefix = style.comparisonKey(dir).trimEnd('/') + "/"
        return entries
            .filterKeys { it.startsWith(prefix) && '/' !in it.removePrefix(prefix) }
            .values
            .map { style.components(it.real).last() }
            .sorted()
    }

    fun at(path: String): Pair<String, FakeNode>? = entries[style.comparisonKey(path)]?.let { it.real to it.node }
}
