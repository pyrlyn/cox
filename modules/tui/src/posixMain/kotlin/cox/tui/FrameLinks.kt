package cox.tui

import cox.render.Link
import cox.render.hidesTarget
import cox.render.resolveLink
import tessera.core.Buffer
import tessera.core.Style
import tessera.terminal.Hyperlinks

/**
 * Which drawn cells a renderer marked as links (`:render`'s [Link]), buffer by buffer. tessera's cells carry no link,
 * so the marks travel beside the buffers they were drawn into, and [resolve] turns them into the OSC 8 targets
 * tessera writes around the runs when it prints a frame or a finished cell. The target always comes from the drawn
 * text, or a declared target that passes the same workspace check, and model text never carries a mark.
 */
internal class FrameLinks {
    // A tessera buffer has identity equality, so it keys its own marks.
    private val marks = HashMap<Buffer, Array<Link?>>()

    /** [width] cells of [buffer]'s row [y] from [x] on link to [link]. */
    fun mark(
        buffer: Buffer,
        x: Int,
        y: Int,
        width: Int,
        link: Link,
    ) {
        val cells = marks.getOrPut(buffer) { arrayOfNulls(buffer.width * buffer.height) }
        for (cx in x until minOf(x + width, buffer.width)) {
            if (buffer.inBounds(cx, y)) {
                cells[y * buffer.width + cx] =
                    link
            }
        }
    }

    /**
     * Marks [text] where it is drawn whole on [buffer]'s row [y], after the first [after] there; text cut short by
     * the width is not there to find, so a shortened path never links.
     */
    fun markText(
        buffer: Buffer,
        y: Int,
        after: String,
        text: String,
        link: Link,
    ) {
        if (text.isEmpty() || !buffer.inBounds(0, y)) return
        val columns = ArrayList<Int>()
        val row = StringBuilder()
        for (x in 0 until buffer.width) {
            val symbol = buffer.symbol(x, y)
            if (symbol == Buffer.CONTINUATION) continue
            repeat(symbol.length) { columns += x }
            row.append(symbol)
        }
        val lead = row.indexOf(after)
        val at = if (lead < 0) -1 else row.indexOf(text, lead + after.length)
        if (at < 0) return
        val start = columns[at]
        val end = columns[at + text.length - 1]
        val last = if (end + 1 < buffer.width && buffer.symbol(end + 1, y) == Buffer.CONTINUATION) end + 1 else end
        mark(buffer, start, y, last - start + 1, link)
    }

    /** Copies the marks of [count] rows of [from] from [fromY] to [to] at [toY], as `copyRows` copies the cells. */
    fun copy(
        from: Buffer,
        fromY: Int,
        to: Buffer,
        toY: Int,
        count: Int,
    ) {
        val source = marks[from] ?: return
        for (dy in 0 until count) {
            for (x in 0 until minOf(from.width, to.width)) {
                source[(fromY + dy) * from.width + x]?.let { mark(to, x, toY + dy, 1, it) }
            }
        }
    }

    /**
     * The OSC 8 targets of [buffer]'s marked runs, or null when it links nothing. A run's target is resolved under
     * the workspace [cwd]; a run that touches the right edge may be the first half of a wrapped URL, so it stays
     * plain. Without [emit] (a terminal without OSC 8) nothing links, and only a run whose target the text does not
     * show is underlined, the one hint that it exists; a run the text names needs no promise the terminal cannot keep.
     */
    fun resolve(
        buffer: Buffer,
        cwd: String,
        emit: Boolean,
    ): Hyperlinks? {
        val cells = marks[buffer] ?: return null
        val targets = arrayOfNulls<String>(cells.size)
        for (run in runs(buffer, cells)) {
            val row = run.y * buffer.width
            val text = (run.start until run.end).joinToString("") { buffer.symbol(it, run.y) }
            val target = resolveLink(run.link, text, cwd)?.takeIf { run.end < buffer.width } ?: continue
            when {
                emit -> targets.fill(target, row + run.start, row + run.end)
                run.link.hidesTarget -> for (x in run.start until run.end) buffer.patchStyle(x, run.y, Style.Underline)
            }
        }
        return if (targets.all { it == null }) null else Hyperlinks { x, y -> targets[y * buffer.width + x] }
    }

    /** One stretch of cells on row [y], from [start] until [end], marked with the same [link]. */
    private class Run(
        val link: Link,
        val y: Int,
        val start: Int,
        val end: Int,
    )

    private fun runs(
        buffer: Buffer,
        cells: Array<Link?>,
    ): List<Run> =
        buildList {
            for (y in 0 until buffer.height) {
                var x = 0
                while (x < buffer.width) {
                    val link = cells[y * buffer.width + x]
                    val start = x++
                    if (link != null) {
                        while (x < buffer.width && cells[y * buffer.width + x] == link) x++
                        add(Run(link, y, start, x))
                    }
                }
            }
        }
}
