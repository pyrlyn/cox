package cox.sandbox.testkit

import cox.sandbox.PathStyle
import cox.sandbox.Utf8Order
import cox.sandbox.comparisonKey
import cox.sandbox.components
import cox.sandbox.parent
import cox.sandbox.render
import cox.sandbox.rootLength

/** One stored entry: its spelling as created, what it is, and its modification time. */
internal data class FakeEntry(
    val real: String,
    val node: FakeNode,
    val modifiedNanos: Long,
)

/**
 * The storage behind a [FakeTree]: entries by literal path, no symlink ever followed. There is no clock: every entry
 * made or replaced takes the next tick, so creation order is modification order and a test that does not care about
 * times still sorts the same way every run.
 */
internal class FakeEntries(
    val style: PathStyle,
) {
    private val entries = mutableMapOf<String, FakeEntry>()
    private var clock = 0L

    init {
        if (style == PathStyle.POSIX) dir("/")
    }

    fun dir(path: String) {
        val parts = style.components(path)
        for (end in style.rootLength(parts)..parts.size) {
            val prefix = style.render(parts.take(end))
            val key = style.comparisonKey(prefix)
            if (key !in entries) entries[key] = FakeEntry(prefix, FakeNode.Dir, ++clock)
        }
    }

    fun put(
        path: String,
        node: FakeNode,
        modifiedNanos: Long = ++clock,
    ) {
        style.parent(path)?.let { dir(it) }
        entries[style.comparisonKey(path)] = FakeEntry(style.render(style.components(path)), node, modifiedNanos)
    }

    fun touch(
        path: String,
        modifiedNanos: Long,
    ) {
        val key = style.comparisonKey(path)
        val entry = requireNotNull(entries[key]) { "nothing at $path" }
        entries[key] = entry.copy(modifiedNanos = modifiedNanos)
    }

    fun remove(path: String) {
        val prefix = style.comparisonKey(path)
        entries.keys.removeAll { it == prefix || it.startsWith("$prefix/") }
    }

    // A rename keeps every moved entry's time, as rename(2) does.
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
        for (entry in moved) put(target + entry.real.removePrefix(source), entry.node, entry.modifiedNanos)
    }

    fun list(dir: String): List<String> {
        val prefix = style.comparisonKey(dir).trimEnd('/') + "/"
        return entries
            .filterKeys { it.startsWith(prefix) && '/' !in it.removePrefix(prefix) }
            .values
            .map { style.components(it.real).last() }
            .sortedWith(Utf8Order)
    }

    fun at(path: String): FakeEntry? = entries[style.comparisonKey(path)]
}
