package cox.glob

/**
 * Reads a pattern into tokens. Alternatives are kept as a stack of open branches: `{` opens a group, `,` inside a
 * group starts its next branch, `}` folds the group's branches into one token of the branch around it.
 */
internal class Parser(
    pattern: String,
) {
    private val cursor = Cursor(pattern)
    private val branches = mutableListOf(mutableListOf<Token>())

    // Where each open group's first branch sits in [branches].
    private val groups = mutableListOf<Int>()

    fun parse(): List<Token> {
        while (true) {
            when (val char = cursor.bump() ?: break) {
                "?" -> push(Token.One)
                "*" -> star()
                "[" -> push(ClassParser(cursor).parse())
                "{" -> open()
                "}" -> close()
                "," -> comma()
                "\\" -> push(Token.Literal(cursor.bump() ?: cursor.fail(DANGLING_ESCAPE)))
                else -> push(Token.Literal(char))
            }
        }
        if (branches.size > 1) cursor.fail(UNCLOSED_ALTERNATES)
        return branches.single()
    }

    private fun open() {
        groups += branches.size
        branches += mutableListOf<Token>()
    }

    private fun close() {
        val start = groups.removeLastOrNull() ?: cursor.fail(UNOPENED_ALTERNATES)
        val group = branches.subList(start, branches.size)
        val token = Token.Alternates(group.map { it.toList() })
        group.clear()
        push(token)
    }

    // A comma outside every group is an ordinary character.
    private fun comma() {
        if (groups.isEmpty()) push(Token.Literal(",")) else branches += mutableListOf<Token>()
    }

    private fun push(vararg tokens: Token) {
        branches.last() += tokens
    }

    private fun star() {
        val before = cursor.previous
        when {
            cursor.peek() != "*" -> push(Token.Star)
            else -> doubleStar(before)
        }
    }

    // The second star is consumed here. A double star is recursive only as a whole path component; otherwise it
    // is two plain stars.
    private fun doubleStar(before: String?) {
        cursor.bump()
        val branch = branches.last()
        when {
            branch.isEmpty() -> leading()
            before != SLASH && (branches.size <= 1 || (before != "," && before != "{")) -> push(Token.Star, Token.Star)
            else -> trailing(branch)
        }
    }

    // At the start of a pattern or an alternative, a double star followed by the end or a slash is recursive and
    // swallows that slash.
    private fun leading() {
        val after = cursor.peek()
        if (after == null || after == SLASH) {
            push(Token.RecursivePrefix)
            cursor.bump()
        } else {
            push(Token.Star, Token.Star)
        }
    }

    // After a slash: the end of the pattern or of an alternative makes a suffix, a further slash a middle
    // component (which swallows it), anything else two plain stars. The slash in front becomes part of the token.
    private fun trailing(branch: MutableList<Token>) {
        val after = cursor.peek()
        val suffix =
            when {
                after == null -> true
                (after == "," || after == "}") && branches.size > 1 -> true
                after == SLASH -> false
                else -> null
            }
        if (suffix == null) {
            push(Token.Star, Token.Star)
        } else {
            if (after == SLASH) cursor.bump()
            val replaced = branch.removeAt(branch.lastIndex)
            push(
                when {
                    replaced == Token.RecursivePrefix || replaced == Token.RecursiveSuffix -> replaced
                    suffix -> Token.RecursiveSuffix
                    else -> Token.RecursiveMiddle
                },
            )
        }
    }

    private companion object {
        const val SLASH = "/"
        const val DANGLING_ESCAPE = "dangling '\\'"
        const val UNOPENED_ALTERNATES = "unopened alternate group; missing '{' (maybe escape '}' with '[}]'?)"
        const val UNCLOSED_ALTERNATES = "unclosed alternate group; missing '}' (maybe escape '{' with '[{]'?)"
    }
}
