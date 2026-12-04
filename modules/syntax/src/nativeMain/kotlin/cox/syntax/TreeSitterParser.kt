package cox.syntax

import cox.syntax.grammars.tree_sitter_bash
import cox.syntax.grammars.tree_sitter_dockerfile
import cox.syntax.grammars.tree_sitter_go
import cox.syntax.grammars.tree_sitter_python
import cox.syntax.grammars.tree_sitter_rust
import cox.syntax.grammars.tree_sitter_tsx
import cox.syntax.grammars.tree_sitter_typescript
import io.github.treesitter.ktreesitter.Language
import io.github.treesitter.ktreesitter.Node
import io.github.treesitter.ktreesitter.Parser
import kotlinx.cinterop.ExperimentalForeignApi

/**
 * [SyntaxParser] over tree-sitter and the grammars compiled into this library. A parser is made per call: making one
 * costs far less than a parse, and a shared one could not be used from two threads.
 */
public object TreeSitterParser : SyntaxParser {
    override fun parse(
        grammar: Grammar,
        source: String,
    ): SyntaxNode? =
        try {
            val tree = Parser(languageOf(grammar)).parse(source)
            // The node keeps the tree alive: a ktreesitter node holds a reference to the tree it came from.
            TreeSitterNode(tree.rootNode, source.encodeToByteArray())
        } catch (_: IllegalStateException) {
            // "Parsing failed": the library's way of saying the parser gave up, which callers treat as "no tree".
            null
        } catch (_: IllegalArgumentException) {
            // A grammar built for an ABI this tree-sitter does not read; the build pins both, so only a bad pin.
            null
        }
}

/** The compiled-in grammar for [grammar]. */
@OptIn(ExperimentalForeignApi::class)
internal fun languageOf(grammar: Grammar): Language {
    val pointer =
        when (grammar) {
            Grammar.BASH -> tree_sitter_bash()
            Grammar.GO -> tree_sitter_go()
            Grammar.PYTHON -> tree_sitter_python()
            Grammar.RUST -> tree_sitter_rust()
            Grammar.TSX -> tree_sitter_tsx()
            Grammar.TYPESCRIPT -> tree_sitter_typescript()
            Grammar.DOCKERFILE -> tree_sitter_dockerfile()
        }
    return Language(requireNotNull(pointer) { "the $grammar grammar returned no language" })
}

/** A tree-sitter node behind [SyntaxNode]; [source] is the UTF-8 text the byte offsets point into. */
private class TreeSitterNode(
    private val node: Node,
    private val source: ByteArray,
) : SyntaxNode {
    override val kind: String get() = node.type
    override val isNamed: Boolean get() = node.isNamed
    override val hasError: Boolean get() = node.hasError
    override val startByte: Int get() = node.startByte.toInt()
    override val endByte: Int get() = node.endByte.toInt()
    override val startRow: Int get() = node.startPoint.row.toInt()
    override val endRow: Int get() = node.endPoint.row.toInt()
    override val text: String get() = source.decodeToString(startByte, endByte)
    override val children: List<SyntaxNode> get() = node.children.map { TreeSitterNode(it, source) }

    override fun child(name: String): SyntaxNode? = node.childByFieldName(name)?.let { TreeSitterNode(it, source) }
}
