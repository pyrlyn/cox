package cox.app

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.launch

/**
 * One session's patch batches and its canvas updates, ending with `ended` once the patches end. A send waits while
 * the queue is full, which is the backpressure: the session keeps folding meanwhile, and a canvas update waits in its
 * own queue. Both pulls lose nothing when cancelled, so a stopped pump leaves the next one everything.
 */
internal fun CoroutineScope.pump(
    live: LiveSession,
    out: SendChannel<Line>,
): Job =
    launch {
        val session = live.id
        val canvas =
            launch {
                while (true) {
                    val update = live.plugins.nextCanvas() ?: break
                    out.send(notification(ServerEvent.PluginCanvas(session, update)))
                }
            }
        while (true) {
            val patches = live.nextPatches() ?: break
            out.send(notification(ServerEvent.Patches(session, patches)))
        }
        canvas.cancelAndJoin()
        out.send(notification(ServerEvent.Ended(session)))
    }

internal fun notification(event: ServerEvent): Line = Line.Notification(WIRE_VERSION, event)
