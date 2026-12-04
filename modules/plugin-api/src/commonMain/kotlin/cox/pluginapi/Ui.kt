package cox.pluginapi

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

// The widget tree a plugin returns from `cox_render` and `cox_render_item`: declarative and closed, so the host alone
// decides how anything is drawn. Colours are style tokens naming the terminal theme's fields, never raw values, so
// themes, `NO_COLOR` and colour downgrade keep working for plugin output too. Pure data here; the host sanitizes
// every string where it draws it.

/** At most this many [Widget] nodes per render. */
public const val MAX_NODES: Int = 512

/** At most this nesting depth; the root is depth 1. */
public const val MAX_DEPTH: Int = 8

/** At most this many bytes of span text per render. */
public const val MAX_TEXT_BYTES: Int = 16 * 1024

/** Longest [Span.link] a host passes on; the text cap above counts span text, not this. */
public const val MAX_LINK_BYTES: Int = 2048

/** Largest package image a host reads for a [Widget.Image]. */
public const val MAX_IMAGE_BYTES: Int = 256 * 1024

/**
 * Whether [link] has a form a host may open for a plugin: an `https://` URL, or a relative path with an optional
 * `:line` suffix. The one rule every surface applies before it draws or opens a link, so the terminal and the app
 * cannot drift. It checks the form only; a path that leaves the workspace is refused where the workspace is known.
 */
public fun isLink(link: String): Boolean {
    val plain =
        link.isNotEmpty() && link.utf8Length() <= MAX_LINK_BYTES &&
            link.none { it.isControlCode() || it.isWhitespace() }
    return plain &&
        if (link.startsWith("https://")) {
            link.length > "https://".length
        } else {
            val tail = link.substringAfterLast(':', "")
            // A `:line` suffix is a number; anything else after a colon makes the whole text a (refused) path.
            val path = if (':' in link && tail.toUIntOrNull() != null) link.substringBeforeLast(':') else link
            path.isNotEmpty() && !path.startsWith('/') && ':' !in path && '\\' !in path
        }
}

/**
 * A theme field. The permission-mode tints are left out on purpose: the composer's mode colour is a trust signal a
 * plugin must not imitate.
 */
@Serializable
public enum class StyleToken {
    /** The body colour. */
    @SerialName("text")
    Text,

    /** De-emphasised text. */
    @SerialName("dim")
    Dim,

    /** The accent. */
    @SerialName("accent")
    Accent,

    /** The person's own text. */
    @SerialName("user")
    User,

    /** The agent's text. */
    @SerialName("agent")
    Agent,

    /** Tool output. */
    @SerialName("tool")
    Tool,

    /** Success. */
    @SerialName("ok")
    Ok,

    /** A warning. */
    @SerialName("warn")
    Warn,

    /** An error. */
    @SerialName("error")
    Error,

    /** An added diff line. */
    @SerialName("diff_add")
    DiffAdd,

    /** A removed diff line. */
    @SerialName("diff_del")
    DiffDel,

    /** A diff hunk header. */
    @SerialName("diff_hunk")
    DiffHunk,

    /** Borders. */
    @SerialName("border")
    Border,

    /** The selected row. */
    @SerialName("selection")
    Selection,
}

/** A run of text with one style. */
@Serializable
public data class Span(
    /** The text; the host sanitizes it before drawing. */
    val text: String,
    /** Its colour role. */
    val style: StyleToken = StyleToken.Text,
    /** Bold. */
    val bold: Boolean = false,
    /** Italic. */
    val italic: Boolean = false,
    /**
     * An `https://` URL or a workspace-relative path; the host drops anything else to plain text and opens a link only
     * on a click.
     */
    val link: String? = null,
)

/** One row of spans. */
public typealias Line = List<Span>

/** The closed set of widgets. On the wire each one is an object with one key, its snake_case name. */
@Serializable(with = WidgetSerializer::class)
public sealed interface Widget {
    /** Plain lines (`text`). */
    public data class Text(
        val lines: List<Line>,
    ) : Widget

    /** Lines with an optional highlighted index (`list`). */
    @Serializable
    public data class SelectList(
        /** The rows. */
        val items: List<Line>,
        /** The highlighted row. */
        val selected: ULong? = null,
    ) : Widget

    /** A table; a column without a width shares the rest equally. */
    @Serializable
    public data class Table(
        /** Column headings. */
        val header: List<Span>,
        /** One cell per column. */
        val rows: List<List<Span>>,
        /** Column widths in cells. */
        val widths: List<UShort> = emptyList(),
    ) : Widget

    /** Aligned `key: value` rows (`key_value`). */
    public data class KeyValue(
        val rows: List<KeyValueRow>,
    ) : Widget

    /** A one-row progress bar; `ratio` is clamped to `0..=1`. */
    @Serializable
    public data class Gauge(
        /** Fraction done. */
        val ratio: Double,
        /** Text before the bar. */
        val label: Span = Span(""),
    ) : Widget

    /** Children side by side or stacked; a child without a size shares the rest. */
    @Serializable
    public data class Stack(
        /** Stacked top to bottom rather than left to right. */
        val vertical: Boolean,
        /** The children. */
        val children: List<Widget>,
        /** Rows (vertical) or columns (horizontal) per child. */
        val sizes: List<UShort> = emptyList(),
    ) : Widget

    /**
     * A package-relative PNG the desktop draws; the terminal draws `alt` as one dim line. A path, never a URL, so the
     * host never fetches for a plugin.
     */
    @Serializable
    public data class Image(
        /** Path inside the plugin package. */
        val path: String,
        /** Accessibility label and the terminal fallback. */
        val alt: String,
    ) : Widget

    /** A bordered box around one child. */
    @Serializable
    public data class Block(
        /** Title on the top border. */
        val title: Span? = null,
        /** The content. */
        val child: Widget,
    ) : Widget
}

/** One row of a [Widget.KeyValue]: the key, then the value's spans. On the wire a two-element array. */
@Serializable(with = KeyValueRowSerializer::class)
public data class KeyValueRow(
    val key: Span,
    val values: List<Span>,
)

/**
 * Whether the tree fits the node, depth and text caps. The walk stops at the first breach, so an oversize tree costs
 * no more than a legal one to reject.
 */
public fun Widget.withinLimits(): Boolean = fits(1, Spent())

private class Spent {
    var nodes = 0
    var text = 0

    fun addText(bytes: Int): Boolean {
        text += bytes
        return text <= MAX_TEXT_BYTES
    }

    fun add(spans: List<Span>): Boolean = addText(spans.sumOf { it.text.utf8Length() })
}

private fun Widget.fits(
    depth: Int,
    spent: Spent,
): Boolean {
    spent.nodes++
    return depth <= MAX_DEPTH &&
        spent.nodes <= MAX_NODES &&
        when (this) {
            is Widget.Text -> spent.add(lines.flatten())
            is Widget.SelectList -> spent.add(items.flatten())
            is Widget.Table -> spent.add(header + rows.flatten())
            is Widget.KeyValue -> spent.add(rows.flatMap { listOf(it.key) + it.values })
            is Widget.Gauge -> spent.add(listOf(label))
            is Widget.Image -> spent.addText(path.utf8Length() + alt.utf8Length())
            is Widget.Stack -> children.all { it.fits(depth + 1, spent) }
            is Widget.Block -> spent.add(listOfNotNull(title)) && child.fits(depth + 1, spent)
        }
}
