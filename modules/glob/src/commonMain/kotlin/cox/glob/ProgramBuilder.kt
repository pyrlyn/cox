package cox.glob

import cox.glob.Program.State

/**
 * Builds a [Program] back to front: every piece is compiled with the state that follows it already known, so no
 * state is ever patched after the fact except the loop of a star.
 */
internal class ProgramBuilder {
    val states: MutableList<State> = mutableListOf(State.Accept)

    fun sequence(
        tokens: List<Token>,
        next: Int,
    ): Int = tokens.foldRight(next) { token, after -> token(token, after) }

    /** Any run of bytes, then [next]. */
    fun star(next: Int): Int {
        val loop = add(State.Split(IntArray(0)))
        val step = add(State.Consume(ANY_BYTE, loop))
        states[loop] = State.Split(intArrayOf(step, next))
        return loop
    }

    private fun token(
        token: Token,
        next: Int,
    ): Int =
        when (token) {
            is Token.Literal -> Utf8.bytes(token.char).foldRight(next) { byte, after -> consume(only(byte), after) }
            Token.One -> consume(ANY_BYTE, next)
            Token.Star -> star(next)
            Token.RecursivePrefix -> split(split(slash(next), next), star(slash(next)))
            Token.RecursiveSuffix -> slash(star(next))
            Token.RecursiveMiddle -> split(slash(next), slash(star(slash(next))))
            is Token.Class -> consume(ClassBytes.of(token), next)
            is Token.Alternates -> alternates(token, next)
        }

    // An alternative that compiles to nothing at all is dropped, so `foo{,.txt}` does not match `foo`; a group
    // of nothing but such alternatives disappears and matches the empty string.
    private fun alternates(
        group: Token.Alternates,
        next: Int,
    ): Int {
        val kept = group.branches.filterNot(::compilesToNothing)
        return if (kept.isEmpty()) next else add(State.Split(kept.map { sequence(it, next) }.toIntArray()))
    }

    private fun compilesToNothing(branch: List<Token>): Boolean =
        branch.all { it is Token.Alternates && it.branches.all(::compilesToNothing) }

    private fun slash(next: Int): Int = consume(only(SLASH), next)

    private fun split(
        first: Int,
        second: Int,
    ): Int = add(State.Split(intArrayOf(first, second)))

    private fun consume(
        bytes: BooleanArray,
        next: Int,
    ): Int = add(State.Consume(bytes, next))

    private fun add(state: State): Int {
        states += state
        return states.lastIndex
    }

    companion object {
        /** The accepting state every program ends in. */
        const val ACCEPT = 0

        private val SLASH = '/'.code
        private val ANY_BYTE = BooleanArray(Utf8.BYTE_VALUES) { true }

        private fun only(byte: Int): BooleanArray = BooleanArray(Utf8.BYTE_VALUES).also { it[byte] = true }
    }
}
