package cox.syntax

/**
 * One definition a file declares: the single source both the outline listing and a lookup by symbol derive from, so
 * the two never disagree about what a file defines.
 */
public data class Def(
    /** Qualified by the enclosing impl, trait or class (`Foo::bar`); empty when the grammar gives the node no name. */
    public val name: String,
    /** First line of the whole definition, body included; 1-based. */
    public val start: Int,
    /** Last line of the whole definition; 1-based and inclusive. */
    public val end: Int,
    /** The definition's header on one line: everything before its body. */
    public val signature: String,
) {
    /**
     * Whether [query] names this definition. It may use `::` or `.` between segments and may leave out leading ones:
     * `bar` finds `Foo::bar`, since the caller rarely knows the container.
     */
    public fun matches(query: String): Boolean {
        val wanted = normalize(query)
        return name.isNotEmpty() && (name == wanted || name.endsWith("$SEPARATOR$wanted"))
    }
}

/**
 * The definitions [query] names. An exact qualified name wins over suffix matches, so `bar` still resolves to a free
 * `fn bar` when a method `Foo::bar` exists too.
 */
public fun findSymbol(
    defs: List<Def>,
    query: String,
): List<Def> {
    val wanted = normalize(query)
    return defs.filter { it.name == wanted }.ifEmpty { defs.filter { it.matches(wanted) } }
}

/**
 * A file's shape as `start-end: signature` rows, so a reader can ask for exactly that span next instead of guessing
 * where an item ends. Rust, TypeScript, Python and Go go through [parser]; everything else, and every file when
 * there is no parser, falls back to markdown headings or lines that open with a definition keyword.
 */
public class Outlines(
    private val parser: SyntaxParser?,
) {
    /** The outline of [content], whose grammar is picked by the extension of [path]. Never fails on an unknown file. */
    public fun outline(
        path: String,
        content: String,
    ): String {
        val rows = parsedRows(path, content).ifEmpty { fallbackRows(extension(path), content) }
        return if (rows.isEmpty()) NO_ENTRIES else rows.joinToString("\n") { it.text }
    }

    /**
     * The rows of [outline] for a listing of many files that nobody asked to see one by one; empty when [content]
     * defines nothing. A row found without a grammar ends before its `=`: it names the thing, and what a script
     * exports under that name may be a secret.
     */
    public fun names(
        path: String,
        content: String,
    ): List<String> =
        parsedRows(path, content)
            .ifEmpty { fallbackRows(extension(path), content).map { it.nameOnly() } }
            .map { it.text }

    private fun parsedRows(
        path: String,
        content: String,
    ): List<Row> = definitions(path, content).orEmpty().map { Row(it.start, it.end, it.signature) }

    /**
     * Every definition of [content] in source order, or null when the extension has no grammar, there is no parser
     * or the parse fails: a caller can tell "unsupported file" from "no such symbol".
     */
    public fun definitions(
        path: String,
        content: String,
    ): List<Def>? {
        val language = LANGUAGES[extension(path)]
        val root = language?.let { parser?.parse(it.grammar, content) }
        return root?.let { node ->
            val defs = mutableListOf<Def>()
            collect(node, language.kinds, "", defs)
            // A nested item is visited after its parent, so a stable sort by line keeps the listing top to bottom.
            defs.sortedBy { it.start }
        }
    }
}

internal const val SEPARATOR: String = "::"

internal const val NO_ENTRIES: String = "(no outline entries found)"

private class Row(
    val start: Int,
    val end: Int,
    val signature: String,
) {
    val text: String get() = "$start-$end: $signature"

    fun nameOnly(): Row = Row(start, end, signature.substringBefore('=').trimEnd())
}

/** A grammar and the node kinds that count as a definition in it. */
private class Language(
    val grammar: Grammar,
    val kinds: Set<String>,
)

private val TYPESCRIPT_KINDS =
    setOf(
        "function_declaration",
        "method_definition",
        "class_declaration",
        "interface_declaration",
        "type_alias_declaration",
    )

private val RUST =
    Language(
        Grammar.RUST,
        setOf("function_item", "struct_item", "enum_item", "trait_item", "impl_item", "type_item"),
    )
private val TYPESCRIPT = Language(Grammar.TYPESCRIPT, TYPESCRIPT_KINDS)
private val TSX = Language(Grammar.TSX, TYPESCRIPT_KINDS)
private val PYTHON = Language(Grammar.PYTHON, setOf("function_definition", "class_definition"))
private val GO = Language(Grammar.GO, setOf("function_declaration", "method_declaration", "type_declaration"))

private val LANGUAGES: Map<String, Language> =
    mapOf(
        "rs" to RUST,
        "ts" to TYPESCRIPT,
        "mts" to TYPESCRIPT,
        "cts" to TYPESCRIPT,
        "tsx" to TSX,
        "py" to PYTHON,
        "go" to GO,
    )

/** Kinds whose name qualifies the definitions nested inside them. */
private val CONTAINERS = setOf("impl_item", "trait_item", "class_declaration", "class_definition")

private val MARKDOWN = setOf("md", "markdown")

private val KEYWORDS = listOf("fn ", "fn(", "def ", "class ", "func ", "pub ", "export ")

private const val SIGNATURE_TAIL = "{;:"

private val WHITESPACE = Regex("\\s+")

private fun normalize(name: String): String = name.trim().replace(".", SEPARATOR)

/** The text after the last dot of the file name; empty for a dotfile or a name without one. */
private fun extension(path: String): String {
    val name = path.substringAfterLast('/')
    val dot = name.lastIndexOf('.')
    return if (dot <= 0) "" else name.substring(dot + 1)
}

private fun collect(
    node: SyntaxNode,
    kinds: Set<String>,
    prefix: String,
    out: MutableList<Def>,
) {
    for (child in node.children) {
        var inner = prefix
        if (child.kind in kinds) {
            val name = defName(child)
            val qualified =
                when {
                    name.isEmpty() -> ""
                    prefix.isEmpty() -> name
                    else -> "$prefix$SEPARATOR$name"
                }
            out += Def(qualified, child.startRow + 1, child.endRow + 1, signature(child))
            if (child.kind in CONTAINERS && qualified.isNotEmpty()) inner = qualified
        }
        collect(child, kinds, inner, out)
    }
}

/**
 * The definition's own name. An `impl` is named by the type it extends and a Go method by its receiver type (Go
 * declares methods outside the type), so both qualify like a method inside a class.
 */
private fun defName(node: SyntaxNode): String =
    when (node.kind) {
        "impl_item" -> {
            node
                .child("type")
                ?.text
                ?.substringBefore('<')
                ?.trim()
                .orEmpty()
        }

        "method_declaration" -> {
            val name = node.child("name")?.text.orEmpty()
            val receiver = node.child("receiver")?.let { firstOfKind(it, "type_identifier") }
            if (receiver == null) name else "${receiver.text}$SEPARATOR$name"
        }

        "type_declaration" -> {
            node.children
                .firstOrNull { it.kind == "type_spec" }
                ?.child("name")
                ?.text
                .orEmpty()
        }

        else -> {
            node.child("name")?.text.orEmpty()
        }
    }

private fun firstOfKind(
    node: SyntaxNode,
    kind: String,
): SyntaxNode? = if (node.kind == kind) node else node.children.firstNotNullOfOrNull { firstOfKind(it, kind) }

/**
 * The node's header: everything before its body, collapsed to one line. "A definition up to its block child" is the
 * same shape in every grammar here, so no per-language query is needed.
 */
private fun signature(node: SyntaxNode): String {
    val body = node.children.firstOrNull { it.kind.endsWith("block") || it.kind.endsWith("_body") || it.kind == "body" }
    val length = ((body?.startByte ?: node.endByte) - node.startByte).coerceAtLeast(0)
    val header = node.text.encodeToByteArray().decodeToString(0, length)
    return header
        .trim()
        .replace(WHITESPACE, " ")
        .trimEnd { it in SIGNATURE_TAIL }
        .trim()
}

/** Without a grammar: markdown headings, else lines that open with a definition-shaped keyword. */
private fun fallbackRows(
    extension: String,
    content: String,
): List<Row> {
    val markdown = extension in MARKDOWN
    return content.lines().mapIndexedNotNull { index, line ->
        val trimmed = line.trimStart()
        val opens = if (markdown) trimmed.startsWith('#') else KEYWORDS.any { trimmed.startsWith(it) }
        // A keyword line has no body span, so it starts and ends on the same line.
        if (opens) Row(index + 1, index + 1, trimmed) else null
    }
}
