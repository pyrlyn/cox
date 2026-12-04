package cox.core

import cox.protocol.ToolCall

/**
 * A denied read path is denied however it arrives. `cat ~/.ssh/id_rsa` is a read-only shell command, and no
 * shell rule can list every program that reads a file, so the `Read` path denies also judge the paths any call
 * names: every word of its subject and of each command of a split line, the opaque ones included.
 */
internal class ReadPathGuard(
    deny: List<Rule>,
    private val home: String?,
    private val cwd: String,
) {
    private val rules = deny.filter { it.isReadPathRule }

    /** The text of the first read deny rule that covers a path [call] names, or `null`. */
    fun denied(call: ToolCall): String? =
        (listOf(call.subject) + call.segments?.commands.orEmpty())
            .asSequence()
            .flatMap(RuleText::words)
            .mapNotNull { RulePaths.tokenPath(it, home, cwd) }
            .firstNotNullOfOrNull { path -> rules.firstOrNull { it.coversFile(path) }?.raw }
}
