package cox.provider.testkit

import cox.protocol.Caps
import cox.protocol.Content
import cox.protocol.Job
import cox.protocol.ModelId
import cox.protocol.Provider
import cox.protocol.ProviderError
import cox.protocol.ProviderEvent
import cox.protocol.ProviderException
import cox.protocol.ProviderId
import cox.protocol.Request
import cox.protocol.Usage
import cox.tokens.estimate
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.math.ceil

/**
 * A provider that answers from a [Scenario]: one turn per call, as written.
 *
 * [model] is the model the answers report; empty means the model of the request, which is what a loop test wants.
 */
public class Scripted(
    scenario: Scenario,
    private val model: String = "",
) : Provider {
    // Every session of a test, subagents included, shares one instance.
    private val lock = Mutex()
    private val turns = scenario.turn.toMutableList()

    // A scripted run bills nothing; this id is never matched to a price table.
    override val id: ProviderId = ProviderId.Local

    override val capabilities: Caps =
        Caps(cache = false, thinking = false, serverTools = false, countTokens = true, maxContext = Int.MAX_VALUE)

    // Stands in for a vision wire, so an image reaches the request a test inspects.
    override fun acceptsImages(model: ModelId): Boolean = true

    override fun stream(request: Request): Flow<ProviderEvent> =
        flow {
            val turn = lock.withLock { take(request) } ?: throw ProviderException(RAN_OUT)
            val answered =
                if (turn.echoTools) {
                    turn.copy(
                        text =
                            request.tools
                                .map { it.name }
                                .sorted()
                                .joinToString("\n"),
                    )
                } else {
                    turn
                }
            val reported = if (model.isEmpty()) request.model else ModelId(model)
            eventsFor(answered, reported, usageFor(answered, request)).forEach { emit(it) }
        }

    override suspend fun countTokens(request: Request): Int = estimate(request).tokens

    /** How many turns no call has taken yet. */
    public suspend fun remaining(): Int = lock.withLock { turns.size }

    // A marked turn goes to the request that claims it, wherever it sits in the queue; an unmarked turn goes out
    // in order. So a marked turn nobody has claimed yet is never taken by an unrelated caller.
    private fun take(request: Request): TurnSpec? {
        val claimed = turns.indexOfFirst { serves(it, request) && isMarked(it) && claims(it, request) }
        val index = if (claimed >= 0) claimed else turns.indexOfFirst { serves(it, request) && !isMarked(it) }
        return if (index >= 0) turns.removeAt(index) else null
    }

    private fun serves(
        turn: TurnSpec,
        request: Request,
    ): Boolean = if (turn.job != null) turn.job == request.job else request.job != Job.Title

    private fun isMarked(turn: TurnSpec): Boolean = turn.whenContains != null || turn.whenSystemContains != null

    private fun claims(
        turn: TurnSpec,
        request: Request,
    ): Boolean =
        (turn.whenContains == null || says(request, turn.whenContains)) &&
            (turn.whenSystemContains == null || request.system.any { turn.whenSystemContains in it.text })

    // Only spoken text counts. A tool call echoes its input into the caller's own history and a result echoes it
    // again, which would hand a marker meant for one subagent to its parent.
    private fun says(
        request: Request,
        marker: String,
    ): Boolean = request.messages.any { message -> message.content.any { it is Content.Text && marker in it.text } }

    // Not a bill: the input is the same estimate the budget check uses, the output about four bytes a token.
    private fun usageFor(
        turn: TurnSpec,
        request: Request,
    ): Usage {
        val outputBytes =
            turn.text
                .orEmpty()
                .encodeToByteArray()
                .size +
                turn.toolCalls.sumOf {
                    it.input
                        .toString()
                        .encodeToByteArray()
                        .size
                }
        return Usage(
            inputTokens = estimate(request).tokens,
            outputTokens = ceil(outputBytes / OUTPUT_BYTES_PER_TOKEN).toInt(),
            cacheReadTokens = 0,
            cacheWriteTokens = 0,
            estimated = true,
            costUsd = 0.0,
            latencyMs = 0,
        )
    }

    private companion object {
        const val OUTPUT_BYTES_PER_TOKEN = 4.0
        val RAN_OUT = ProviderError.Unsupported("scripted scenario ran out")
    }
}
