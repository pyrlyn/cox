package cox.pluginhost

import cox.pluginapi.AbiJson
import cox.pluginapi.Advice
import cox.pluginapi.CallTarget
import cox.pluginapi.DecideOut
import cox.pluginapi.DecidePoint
import cox.pluginapi.DecideResume
import cox.pluginapi.ModelCall
import cox.pluginapi.NoticeLevel
import cox.pluginapi.OwnProvider
import cox.pluginapi.Question
import cox.protocol.Advisor
import cox.protocol.CoxJson
import cox.protocol.ProviderEvent
import cox.protocol.Request
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.nullable
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.serializer
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.incrementAndFetch
import kotlin.time.Duration
import kotlin.time.TimeSource

/**
 * One plugin as a decision-point source (the archive's `advisor.rs`): the guest's `cox_decide` export behind the
 * protocol's [Advisor]. Only the points of its `decide:<point>` grant lines reach the guest. The core keeps the
 * decision; this carries the question and the answer.
 *
 * A plugin that needs its own model answers in two phases: `cox_decide` returns [DecideOut.Call], the host runs it on
 * the plugin's own provider section once the worker is free (so `cox_provider_stream` cannot wait on the export that
 * asked for it), and `cox_decide_resume` turns the events into advice. The call goes through [ModelCaller.callOwn],
 * the session's budget gate and ledger; the decide call, the call-out and the resume share the point's budget.
 */
@OptIn(ExperimentalAtomicApi::class)
public class PluginAdvisor(
    override val id: String,
    private val host: PluginHost,
    granted: Set<String>,
    /** The plugin's environment, which knows its bound provider sections and takes its notices. */
    private val env: HostEnv? = null,
    /** Where a call-out runs; without it a call-out is silence. */
    private val caller: ModelCaller? = null,
) : Advisor {
    private val points = granted.filter { it.startsWith(GRANT_PREFIX) }.map { it.removePrefix(GRANT_PREFIX) }.toSet()

    // Failures since the last answer or silence; at [STRIKES] the export is not called again in this session.
    private val failures = AtomicInt(0)

    /**
     * A point not granted never reaches the guest. A trap, a timeout, a missing export, output that is not a
     * [DecideOut], a failed or refused call-out, or an answer that does not fit the question is silence, and counts
     * toward [STRIKES]: the core then keeps its static pick.
     */
    override suspend fun advise(
        question: Question,
        budget: Duration,
    ): Advice? {
        val point = AbiJson.encodeToJsonElement(DecidePoint.serializer(), question.point).jsonPrimitive.content
        if (point !in points || failures.load() >= STRIKES) return null
        val deadline = TimeSource.Monotonic.markNow() + budget
        return try {
            val out =
                call(EXPORT_DECIDE, AbiJson.encodeToString(Question.serializer(), question), budget)
                    ?: throw Skipped("grants $point but has no $EXPORT_DECIDE export")
            answered(question, decoded(DECIDE, out), deadline)
                ?.also {
                    if (!question.fits(it.answer)) throw Skipped("the answer does not fit the question")
                }.also { failures.store(0) }
        } catch (skipped: Skipped) {
            strike(skipped.message.orEmpty())
            null
        }
    }

    private suspend fun answered(
        question: Question,
        out: DecideOut,
        deadline: TimeSource.Monotonic.ValueTimeMark,
    ): Advice? =
        when (out) {
            is DecideOut.Reply -> out.advice
            is DecideOut.Call -> callOut(question, out.call, deadline)
        }

    // Runs [call] on the plugin's own section, then `cox_decide_resume`, both inside what is left of the budget.
    private suspend fun callOut(
        question: Question,
        call: ModelCall,
        deadline: TimeSource.Monotonic.ValueTimeMark,
    ): Advice? {
        val (own, caller) = owned(call)
        val request = decoded(call)
        val events = ran(caller, own, request, deadline)
        val resume = DecideResume(question, events.map { CoxJson.encodeToJsonElement(ProviderEvent.serializer(), it) })
        val out =
            call(EXPORT_RESUME, AbiJson.encodeToString(DecideResume.serializer(), resume), -deadline.elapsedNow())
                ?: throw Skipped("returned a call but has no $EXPORT_RESUME export")
        return decoded(RESUMED, out)
    }

    // The section of a call-out, which must be the plugin's own, and the seams it runs through.
    private fun owned(call: ModelCall): Pair<OwnProvider, ModelCaller> {
        val own = (call.target as? CallTarget.Own)?.ownProvider
        val caller = caller
        val why =
            when {
                own == null -> "a decide call-out must target the plugin's own provider"
                env == null || caller == null -> "decide call-outs are not available in this cox"
                !env.ownsProvider(own.name) -> "provider section `${own.name}` is not this plugin's"
                else -> null
            }
        if (why != null || own == null || caller == null) throw Skipped(why.orEmpty())
        return own to caller
    }

    private fun decoded(call: ModelCall): Request =
        try {
            CoxJson.decodeFromJsonElement(Request.serializer(), call.request)
        } catch (bad: SerializationException) {
            throw Skipped("bad request: ${bad.message}", bad)
        } catch (bad: IllegalArgumentException) {
            throw Skipped("bad request: ${bad.message}", bad)
        }

    private suspend fun ran(
        caller: ModelCaller,
        own: OwnProvider,
        request: Request,
        deadline: TimeSource.Monotonic.ValueTimeMark,
    ): List<ProviderEvent> =
        try {
            withTimeout(-deadline.elapsedNow()) { caller.callOwn(id, own.name, own.model, request) }
        } catch (late: TimeoutCancellationException) {
            throw Skipped("the call-out ran past the point's budget", late)
        } catch (failure: CoreFailure) {
            throw Skipped(failure.message.orEmpty(), failure)
        }

    private suspend fun call(
        export: String,
        input: String,
        budget: Duration,
    ): ByteArray? =
        try {
            host.call(Lane.CONTROL, export, input.encodeToByteArray(), budget)
        } catch (error: PluginError) {
            throw Skipped(error.message.orEmpty(), error)
        }

    private fun <T> decoded(
        strategy: DeserializationStrategy<T>,
        output: ByteArray,
    ): T =
        try {
            AbiJson.decodeFromString(strategy, output.decodeToString())
        } catch (bad: SerializationException) {
            throw Skipped("the answer is not advice: ${bad.message}", bad)
        } catch (bad: IllegalArgumentException) {
            throw Skipped("the answer is not advice: ${bad.message}", bad)
        }

    // The first failure of a run and the one that turns the export off each leave one notice, so a dead key or
    // endpoint shows without a notice per question.
    private fun strike(why: String) {
        val text =
            when (failures.incrementAndFetch()) {
                1 -> "decision skipped: $why"
                STRIKES -> "$EXPORT_DECIDE disabled for this session after $STRIKES failures in a row"
                else -> return
            }
        // A full notice queue only loses the notice; the decision is already skipped.
        env?.notify(NoticeLevel.Warn, text)
    }

    private class Skipped(
        why: String,
        cause: Throwable? = null,
    ) : Exception(why, cause)

    public companion object {
        /** The grant line prefix of a decision point (`decide:route`). */
        public const val GRANT_PREFIX: String = "decide:"

        /** Failures in a row that turn `cox_decide` off for the session. */
        public const val STRIKES: Int = 3

        public const val EXPORT_DECIDE: String = "cox_decide"
        public const val EXPORT_RESUME: String = "cox_decide_resume"

        private val DECIDE = serializer<DecideOut>()
        private val RESUMED = Advice.serializer().nullable
    }
}
