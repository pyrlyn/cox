package cox.syntax

/** The languages a [SyntaxParser] reads. */
public enum class Grammar {
    /** POSIX shell and bash command lines. */
    BASH,

    /** Go. */
    GO,

    /** Python. */
    PYTHON,

    /** Rust. */
    RUST,

    /** TypeScript with JSX. */
    TSX,

    /** TypeScript. */
    TYPESCRIPT,
}

/**
 * One node of a parse tree. What reads a tree is written against this and not against the parser library, so it
 * compiles for every target and can be handed a hand-built tree in a test.
 */
public interface SyntaxNode {
    /** The grammar's name for the node: `command`, `function_item`, or the token itself for an anonymous node. */
    public val kind: String

    /** False for punctuation and keywords, which a grammar leaves anonymous. */
    public val isNamed: Boolean

    /** Whether the node or anything below it could not be parsed, or was inserted by the parser to recover. */
    public val hasError: Boolean

    /** Offset of the node's first byte in the UTF-8 source. */
    public val startByte: Int

    /** Offset just past the node's last byte in the UTF-8 source. */
    public val endByte: Int

    /** Zero-based line the node starts on. */
    public val startRow: Int

    /** Zero-based line the node ends on. */
    public val endRow: Int

    /** The node's source text. */
    public val text: String

    /** Every child in source order, anonymous ones included. */
    public val children: List<SyntaxNode>

    /** The child the grammar files under the field [name] (`name`, `body`), or null. */
    public fun child(name: String): SyntaxNode?
}

/** A node's named children: what the grammar treats as structure rather than punctuation. */
public val SyntaxNode.namedChildren: List<SyntaxNode>
    get() = children.filter { it.isNamed }

/**
 * Turns source text into a tree. The real one is tree-sitter and exists on the native targets only; code that needs
 * a tree is given a parser, so it also runs where there is none.
 */
public fun interface SyntaxParser {
    /** The root of [source] read as [grammar], or null when the parser gives up outright. */
    public fun parse(
        grammar: Grammar,
        source: String,
    ): SyntaxNode?
}
