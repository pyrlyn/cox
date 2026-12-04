package cox.mcp

import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.time.Duration

/**
 * The elicitations of one server that wait for a person right now. A call's deadline stops while any does, because
 * answering must not trip the call timeout, and a cancelled call aborts them.
 */
internal class Asking {
    private val open = MutableStateFlow(0)
    private val lock = Mutex()
    private val questions = mutableSetOf<Deferred<*>>()

    /** How many questions are open. */
    val count: StateFlow<Int> get() = open

    /** [block] counted as one open question; `null` when [abortAll] cut it short. */
    suspend fun <T> question(block: suspend () -> T): T? =
        coroutineScope {
            open.update { it + 1 }
            val answer = async { block() }
            lock.withLock { questions += answer }
            try {
                answer.join()
                if (answer.isCancelled) null else answer.await()
            } finally {
                withContext(NonCancellable) { lock.withLock { questions -= answer } }
                open.update { it - 1 }
            }
        }

    /** Cancels every open question; later ones start fresh. */
    suspend fun abortAll() {
        lock.withLock { questions.toList() }.forEach { it.cancel() }
    }
}

/**
 * [block] with a [timeout] that does not count while a question is open; each time the open count changes the full
 * timeout starts again. `null` is a timeout, and [block] is cancelled with it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal suspend fun <T> within(
    asking: Asking,
    timeout: Duration,
    block: suspend () -> T,
): T? =
    coroutineScope {
        val call = async { block() }
        var done: Boolean? = false
        while (done == false) {
            val seen = asking.count.value
            val changed = async { asking.count.first { it != seen } }
            done =
                select {
                    call.onAwait { true }
                    changed.onAwait { false }
                    if (seen == 0) onTimeout(timeout) { null }
                }
            changed.cancel()
        }
        if (done == true) call.await() else null.also { call.cancel() }
    }
