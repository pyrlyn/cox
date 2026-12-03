package cox.glob

/**
 * A pattern as a nondeterministic automaton over bytes, run by keeping the set of live states. The run is linear
 * in the path for any pattern, so a hostile pattern such as `a*a*a*a*b` cannot stall a permission check the way a
 * backtracking matcher would.
 */
internal class Program private constructor(
    private val states: List<State>,
    private val start: Int,
) {
    internal sealed interface State {
        /** Takes one byte whose value is set in [bytes], then goes on at [next]. */
        class Consume(
            val bytes: BooleanArray,
            val next: Int,
        ) : State

        /** Goes on at every one of [targets] without taking a byte. */
        class Split(
            val targets: IntArray,
        ) : State

        data object Accept : State
    }

    fun matches(input: ByteArray): Boolean {
        var live = closure(listOf(start))
        for (byte in input) {
            if (live.isEmpty()) break
            val value = Utf8.unsigned(byte)
            live = closure(live.mapNotNull { (states[it] as? State.Consume)?.takeIf { s -> s.bytes[value] }?.next })
        }
        return live.any { states[it] == State.Accept }
    }

    // Every state reachable from [seeds] without taking a byte, each once.
    private fun closure(seeds: List<Int>): List<Int> {
        val seen = BooleanArray(states.size)
        val out = ArrayList<Int>()
        val stack = ArrayDeque(seeds)
        while (stack.isNotEmpty()) {
            val at = stack.removeLast()
            if (seen[at]) continue
            seen[at] = true
            when (val state = states[at]) {
                is State.Split -> state.targets.forEach { stack.addLast(it) }
                else -> out += at
            }
        }
        return out
    }

    companion object {
        fun of(tokens: List<Token>): Program {
            val builder = ProgramBuilder()
            // A lone double star matches every path; as a leading component it would need a slash somewhere.
            val start =
                if (tokens == listOf(Token.RecursivePrefix)) {
                    builder.star(ProgramBuilder.ACCEPT)
                } else {
                    builder.sequence(tokens, ProgramBuilder.ACCEPT)
                }
            return Program(builder.states, start)
        }
    }
}
