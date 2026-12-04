package cox.tools.shell

import cox.protocol.Risk
import cox.syntax.SyntaxNode
import cox.syntax.namedChildren

private val DOWNLOADERS = setOf("curl", "wget")
private val INTERPRETERS = setOf("sh", "bash", "zsh", "dash", "ksh", "python", "python3", "perl", "ruby", "node")

/** Redirect targets under `/dev/` that discard or echo rather than overwrite a device. */
private val HARMLESS_DEVICES = setOf("/dev/null", "/dev/stdout", "/dev/stderr", "/dev/tty")

/**
 * Variables whose value cannot change what a later command resolves to or how it behaves: locale and display knobs,
 * nothing a program branches on for what it does. Deliberately short; `export`, `declare` and `unset` get no such
 * exception, since re-exporting or unsetting is a wider act than a prefix.
 */
private val SAFE_ASSIGNMENTS = setOf("LC_ALL", "LANG", "TZ", "NO_COLOR")

private const val QUOTES = "'\""
private const val DEVICES = "/dev/"

/** An opening and a closing quote: the shortest word that can be quoted. */
private const val QUOTE_PAIR = 2

/**
 * The nodes of the command a wrapper prefix (`nohup`, `timeout 5`, `env FOO=1`) actually runs, peeled as many layers
 * deep as apply by the same rule [wrapperArgs] uses for risk; [nodes] unchanged when its name is not a wrapper.
 */
internal tailrec fun innermost(nodes: List<SyntaxNode>): List<SyntaxNode> {
    val args = nodes.drop(1)
    val inner = nodes.firstOrNull()?.let { name -> wrapperArgs(base(name.text), args.map { it.text }) }
    return if (inner.isNullOrEmpty()) nodes else innermost(args.takeLast(inner.size))
}

/**
 * The literal script an `eval …`, `sh -c '…'` or `bash -c "…"` runs, when one is visible in [command] (already
 * unwrapped by [innermost]); null for `eval` with no arguments or a `-c` with nothing after it.
 */
internal fun innerCode(command: List<SyntaxNode>): String? {
    val name = command.firstOrNull()?.let { base(it.text) }
    val args = command.drop(1).map { it.text }
    return when (name) {
        "eval" -> {
            if (args.isEmpty()) null else args.joinToString(" ", transform = ::unquote)
        }

        in SHELLS -> {
            val flag = args.indexOfFirst { hasShortFlag(it, 'c') }
            if (flag < 0) null else args.getOrNull(flag + 1)?.let(::unquote)
        }

        else -> {
            null
        }
    }
}

/** `curl … | sh` and friends: remote code straight into an interpreter. */
internal fun pipedIntoInterpreter(pipeline: SyntaxNode): Boolean {
    val names =
        pipeline.namedChildren.filter { it.kind == "command" }.mapNotNull {
            it
                .child(
                    "name",
                )?.text
                ?.let(::base)
        }
    val downloader = names.indexOfFirst { it in DOWNLOADERS }
    return downloader >= 0 && names.drop(downloader + 1).any { it in INTERPRETERS }
}

/** What a redirect can do: nothing when it reads or duplicates a descriptor, more when it writes a path or a device. */
internal fun redirectRisk(redirect: SyntaxNode): Risk {
    val destination = redirect.child("destination")?.text.orEmpty()
    val operator =
        redirect.children
            .firstOrNull { !it.isNamed }
            ?.text
            .orEmpty()
    return when {
        // Reading stdin or duplicating a descriptor changes no file.
        ('<' in operator && '>' !in operator) || destination.all { it in '0'..'9' } -> Risk.READ_ONLY

        !destination.startsWith(DEVICES) -> Risk.EXEC

        destination in HARMLESS_DEVICES -> Risk.READ_ONLY

        else -> Risk.DESTRUCTIVE
    }
}

/** Whether an assignment only sets a variable that cannot change what runs. */
internal fun isSafeAssignment(assignment: SyntaxNode): Boolean = assignment.child("name")?.text in SAFE_ASSIGNMENTS

/**
 * Strips the one layer of matching quotes the shell would remove before running the string: enough for the plain
 * single- or double-quoted scripts `sh -c` normally carries.
 */
private fun unquote(word: String): String {
    val quoted = word.length >= QUOTE_PAIR && word.first() == word.last() && word.first() in QUOTES
    return if (quoted) word.substring(1, word.length - 1) else word
}
