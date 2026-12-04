package cox.tools.shell

import cox.protocol.Risk
import cox.protocol.Segments
import cox.syntax.Grammar
import cox.syntax.SyntaxNode
import cox.syntax.SyntaxParser
import cox.syntax.namedChildren

/**
 * How many nested `eval`/`sh -c` strings are re-parsed before the walk stops descending: a chain of quoted scripts
 * must not make classification loop. Each level still leaves the call opaque and at least [Risk.EXEC].
 */
private const val MAX_INNER_DEPTH = 4

/**
 * Rates a shell command line before anything runs: one walk of its parse tree splits the line on `;`, `&&`, `||`,
 * pipes, `&` and newlines, keeps the riskiest part and lists every simple command for the permission engine to match
 * one by one. Separate from the runner because the engine asks before a process exists, and tests need no terminal.
 *
 * Without a [parser] nothing can be vouched for, so every line is [Risk.EXEC] with opaque segments and the engine
 * asks.
 */
public class ShellClassifier(
    private val parser: SyntaxParser?,
) {
    /** The riskiest thing [command] can do, or [Risk.EXEC] when it cannot be parsed. */
    public fun classify(command: String): Risk = scan(command, 0).risk

    /**
     * The simple commands [command] runs. Opaque when the parse cannot vouch for the whole line: a parse error, no
     * command at all, a substitution, `eval`/`sh -c`, a variable assignment other than a known-safe one (`PATH=… git`
     * runs a different `git`), `export`/`declare`/`unset`, or an output redirect to a path.
     */
    public fun segments(command: String): Segments = scan(command, 0).segments

    private fun scan(
        command: String,
        depth: Int,
    ): Scanned {
        val root = parser?.parse(Grammar.BASH, command)
        return if (root == null) {
            Scanned(Risk.EXEC, Segments(emptyList(), opaque = true))
        } else {
            val walk = Walk(command.encodeToByteArray(), depth, broken = root.hasError || command.isBlank())
            walk.visit(root, parent = null)
            Scanned(walk.risk, Segments(walk.commands.toList(), walk.opaque || walk.commands.isEmpty()))
        }
    }

    /** What one walk collects: the line's risk and the commands the permission engine matches. */
    private inner class Walk(
        private val source: ByteArray,
        private val depth: Int,
        broken: Boolean,
    ) {
        var risk: Risk = if (broken) Risk.EXEC else Risk.READ_ONLY
        var opaque: Boolean = broken
        val commands: MutableList<String> = mutableListOf()

        fun visit(
            node: SyntaxNode,
            parent: String?,
        ) {
            when (node.kind) {
                "command" -> {
                    command(node, parent)
                }

                "pipeline" -> {
                    if (pipedIntoInterpreter(node)) bump(Risk.DESTRUCTIVE)
                }

                "file_redirect" -> {
                    redirectRisk(node).let { bump(it, hides = it != Risk.READ_ONLY) }
                }

                // Output fed back in as words the split never sees as commands.
                "command_substitution", "process_substitution" -> {
                    bump(Risk.EXEC, hides = true)
                }

                // Anything that forks a shell.
                "subshell", "heredoc_redirect", "herestring_redirect" -> {
                    bump(Risk.EXEC)
                }

                // A bare prefix (`FOO=x cmd`, or `FOO=x` alone) is safe only for the known-safe variables.
                "variable_assignment" -> {
                    if (!isSafeAssignment(node)) bump(Risk.EXEC, hides = true)
                }

                // No safe-list here: these do more than set one value for the rest of the line.
                "declaration_command", "unset_command" -> {
                    bump(Risk.EXEC, hides = true)
                }

                else -> {}
            }
            node.children.forEach { visit(it, node.kind) }
        }

        private fun command(
            node: SyntaxNode,
            parent: String?,
        ) {
            val nodes = node.namedChildren.filter { it.kind != "variable_assignment" }
            val words = nodes.map { it.text }
            bump(commandRisk(words), hides = runsCodeString(words))
            // A PowerShell reader is read-only only as the one plain command of a line. Piped or chained, what
            // receives its output is not a reader the walk knows.
            val reader = words.firstOrNull()?.let { isPsReader(base(it)) } == true
            if (reader && parent != null && parent != "program") bump(Risk.EXEC, hides = true)
            // From the name on: a deny rule matches past a leading assignment, which already hides the line from
            // allow rules. A name the parser had to invent after a dangling `&&` has no text and adds nothing.
            push((node.child("name") ?: node).startByte, node.endByte)
            // A deny or ask rule for a wrapped command must see it past `nohup`, `timeout 5` and the like.
            val inner = innermost(nodes)
            val unwrapped = inner.firstOrNull()?.startByte
            if (unwrapped != null && unwrapped != nodes.first().startByte) push(unwrapped, node.endByte)
            // Deny and ask also look inside `eval …` and `sh -c '…'`; allow never can, the line stays opaque.
            val code = if (depth < MAX_INNER_DEPTH) innerCode(inner) else null
            if (code != null) {
                val nested = scan(code, depth + 1)
                bump(nested.risk)
                commands += nested.segments.commands
            }
        }

        private fun bump(
            to: Risk,
            hides: Boolean = false,
        ) {
            if (rank(to) > rank(risk)) risk = to
            if (hides) opaque = true
        }

        private fun push(
            from: Int,
            to: Int,
        ) {
            val text = if (from in 0..to && to <= source.size) source.decodeToString(from, to).trim() else ""
            if (text.isNotEmpty()) commands += text
        }
    }
}

private class Scanned(
    val risk: Risk,
    val segments: Segments,
)

/** Spelled out rather than taken from the declaration order, which is not a promise the enum makes. */
private fun rank(risk: Risk): Int =
    when (risk) {
        Risk.READ_ONLY -> RANK_READ_ONLY
        Risk.WRITE -> RANK_WRITE
        Risk.EXEC -> RANK_EXEC
        Risk.DESTRUCTIVE -> RANK_DESTRUCTIVE
    }

private const val RANK_READ_ONLY = 0
private const val RANK_WRITE = 1
private const val RANK_EXEC = 2
private const val RANK_DESTRUCTIVE = 3
