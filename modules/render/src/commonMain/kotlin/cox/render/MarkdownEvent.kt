package cox.render

/**
 * The parse of Markdown as a stream of open and close tags around text, the shape the archive's renderer read from
 * pulldown-cmark. The walker turns the JetBrains tree into it, so the renderer keeps the archive's rules.
 */
internal sealed interface MarkdownEvent {
    data class Start(
        val tag: Tag,
    ) : MarkdownEvent

    data class End(
        val tag: Tag,
    ) : MarkdownEvent

    data class Text(
        val text: String,
    ) : MarkdownEvent

    data class Code(
        val text: String,
    ) : MarkdownEvent

    data object SoftBreak : MarkdownEvent

    data object HardBreak : MarkdownEvent

    data object Rule : MarkdownEvent

    data class TaskMarker(
        val done: Boolean,
    ) : MarkdownEvent
}

internal sealed interface Tag {
    data class Heading(
        val level: Int,
    ) : Tag

    data object Paragraph : Tag

    data object BlockQuote : Tag

    data class CodeBlock(
        val lang: String,
    ) : Tag

    /** A list; [start] is an ordered list's first number, null for bullets. */
    data class List(
        val start: Long?,
    ) : Tag

    data object Item : Tag

    data object Emphasis : Tag

    data object Strong : Tag

    data object Strikethrough : Tag

    data class Link(
        val destination: String,
    ) : Tag

    data object Table : Tag

    data object TableRow : Tag

    data object TableCell : Tag
}
