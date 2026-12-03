package cox.tools

import cox.syntax.Outlines
import cox.syntax.SyntaxNode

/** A hand-built parse-tree node: what an outline reads from a tree, on a target that has no parser. */
internal class FakeSyntaxNode(
    override val kind: String,
    override val text: String = "",
    private val rows: IntRange = 0..0,
    override val children: List<SyntaxNode> = emptyList(),
    private val fields: Map<String, SyntaxNode> = emptyMap(),
) : SyntaxNode {
    override val isNamed: Boolean = true
    override val hasError: Boolean = false
    override val startByte: Int = 0
    override val endByte: Int get() = text.encodeToByteArray().size
    override val startRow: Int get() = rows.first
    override val endRow: Int get() = rows.last

    override fun child(name: String): SyntaxNode? = fields[name]
}

/** A definition of [kind] spanning the 0-based [rows], named through the grammar field [field]. */
internal fun definition(
    kind: String,
    name: String,
    rows: IntRange,
    vararg inner: SyntaxNode,
    field: String = "name",
): SyntaxNode {
    val label = FakeSyntaxNode("identifier", name)
    return FakeSyntaxNode(kind, "$kind $name", rows, listOf(label) + inner, mapOf(field to label))
}

/** Outlines that parse every file into [root], whatever its text. */
internal fun fixedOutlines(vararg root: SyntaxNode): Outlines =
    Outlines { _, _ -> FakeSyntaxNode("source_file", children = root.toList()) }
