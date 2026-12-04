package cox.provider.anthropic

import cox.protocol.Request

/**
 * Where the `cache_control` blocks of one body go. [Request.cacheBreakpoints] index the concatenation
 * `system ++ messages`: an index below the system size names that system block, anything above names a message,
 * whose last block gets the mark.
 *
 * An index out of range, one naming a system block that may not be cached, or one naming a message left with no
 * blocks is skipped rather than an error: context assembly owns the layout, and a stale index must never fail a
 * turn.
 */
public class Breakpoints private constructor(
    /** Indices into `system`. */
    public val system: Set<Int>,
    /** Indices into `messages`. */
    public val messages: Set<Int>,
) {
    public companion object {
        /** [blockCounts] is the number of blocks each message is sent with. */
        public fun place(
            request: Request,
            blockCounts: List<Int>,
        ): Breakpoints {
            val system = mutableSetOf<Int>()
            val messages = mutableSetOf<Int>()
            var placed = 0
            for (index in request.cacheBreakpoints) {
                if (placed == AnthropicRequest.MAX_BREAKPOINTS) break
                val message = index - request.system.size
                // A repeated index takes a slot again, as it always has: the clamp counts requests, not blocks.
                when {
                    index < 0 -> {}

                    message < 0 -> {
                        if (request.system[index].cache) {
                            system += index
                            placed += 1
                        }
                    }

                    blockCounts.getOrElse(message) { 0 } > 0 -> {
                        messages += message
                        placed += 1
                    }
                }
            }
            return Breakpoints(system, messages)
        }
    }
}
