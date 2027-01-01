package cox.cli

import cox.protocol.ProviderException
import cox.protocol.StoreException
import cox.session.SessionException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext

/**
 * Runs a surface over a session: [block] gets the scope a detached `bash` keeps running in, which ends with it. A
 * refusal, or a session that could not open or run, is `Error: <msg>` on [console] and the failure exit.
 */
internal suspend fun guarded(
    console: Console,
    block: suspend (detached: CoroutineScope) -> Int,
): Int {
    val context = currentCoroutineContext()
    val detached = CoroutineScope(context + SupervisorJob(context[Job]))
    return try {
        block(detached)
    } catch (e: Refused) {
        fail(e.message.orEmpty(), console)
    } catch (e: SessionException) {
        fail(e.error.message, console)
    } catch (e: ProviderException) {
        fail(e.message.orEmpty(), console)
    } catch (e: StoreException) {
        fail(e.message.orEmpty(), console)
    } finally {
        detached.cancel()
    }
}
