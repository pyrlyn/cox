package cox.core

import cox.protocol.ArchiveId
import cox.protocol.ArchivePut
import cox.protocol.CallId
import cox.protocol.Event
import cox.protocol.Level
import cox.protocol.RepoMapReason
import cox.protocol.RepoMapper
import cox.protocol.Risk
import cox.protocol.StoreException
import cox.protocol.ToolCall
import cox.protocol.Workspace
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** The repo map in the requests of a session: its [text], and the [archive] row that holds the same bytes. */
internal class PlacedMap(
    val archive: ArchiveId,
    val text: String,
)

/**
 * Decides when the repo map of a session is drawn, and is the only one to replace it. The map stands at the end of the
 * instructions block, inside the prefix a provider caches, so it changes at three moments and never on its own: before
 * the first turn, when the person asks for it, and after a compaction. A resumed session reads its map back from the
 * archive instead, so it sends the bytes the live one sent.
 *
 * Whatever goes wrong is a notice at most: a session without a map, or with an older one, still runs.
 */
internal class RepoMaps(
    private val live: Live,
) {
    private val setup = live.setup
    private val context = setup.config.context

    private enum class Drawn { PLACED, UNCHANGED, NOTHING, NOT_ARCHIVED, INTERRUPTED }

    /** Before a turn: places the map, unless an earlier turn did or found that there is none. */
    suspend fun start(interrupt: Deferred<Unit>) {
        val mapper = mapper() ?: return
        restore()
        if (!live.dial { repoMapSettled }) draw(mapper, RepoMapReason.SESSION_START, interrupt)
    }

    /** After a compaction: the provider reads everything anew once, and the map may as well be current. */
    suspend fun afterCompaction(interrupt: Deferred<Unit>) {
        val mapper = mapper() ?: return
        restore()
        draw(mapper, RepoMapReason.COMPACTION, interrupt)
    }

    /** `/repomap` says what the session has; `/repomap refresh` draws it anew, which a turn that runs rules out. */
    suspend fun command(
        args: List<String>,
        idle: Boolean,
    ) {
        val mapper = mapper()
        val (level, text) =
            when {
                args.isNotEmpty() && args != listOf(REFRESH) -> {
                    Level.WARN to "unknown /repomap argument `${args.joinToString(" ")}`; use /repomap or $ASK"
                }

                mapper == null -> {
                    Level.INFO to off(context.repomapBudgetTokens)
                }

                args.isEmpty() -> {
                    Level.INFO to shown()
                }

                idle -> {
                    refresh(mapper) ?: return
                }

                else -> {
                    Level.WARN to "a turn is running; refresh the repo map once it is done"
                }
            }
        live.emit(Event.Notice(level, text))
    }

    private fun mapper(): RepoMapper? = setup.repoMapper.takeIf { context.repomapBudgetTokens > 0 }

    private suspend fun shown(): String {
        restore()
        val (map, settled) = live.dial { repoMap to repoMapSettled }
        return when {
            map != null -> {
                val bytes = map.text.encodeToByteArray().size
                "repo map: $bytes bytes in the system prompt; `cox expand ${map.archive.value}` shows it"
            }

            settled -> {
                "this session has no repo map; $ASK draws one"
            }

            else -> {
                "no repo map yet; it is drawn with the first turn"
            }
        }
    }

    // `null` when there is nothing left to say: the session ended, or the notice is out already.
    private suspend fun refresh(mapper: RepoMapper): Pair<Level, String>? {
        val interrupt = live.interruptSignal() ?: return null
        restore()
        return when (draw(mapper, RepoMapReason.REFRESH, interrupt)) {
            Drawn.PLACED -> Level.INFO to "repo map refreshed; the cached prefix starts anew with the next request"
            Drawn.UNCHANGED -> Level.INFO to "repo map unchanged, the cache is kept"
            Drawn.NOTHING -> Level.INFO to "nothing to map here"
            Drawn.INTERRUPTED -> Level.WARN to "interrupted; the repo map is as it was"
            Drawn.NOT_ARCHIVED -> null
        }
    }

    // A session reopened from its rollout. A map that is gone from the archive is not drawn again: that would be the
    // change of the prefix nobody asked for.
    private suspend fun restore() {
        val id = live.read { repoMap }
        if (id == null || live.dial { repoMapSettled }) return
        val text =
            try {
                setup.archive.get(id).decodeToString()
            } catch (_: StoreException) {
                live.emit(Event.Notice(Level.WARN, "repo map ${id.value} is not in the archive; going on without one"))
                null
            }
        live.dial {
            repoMap = text?.let { PlacedMap(id, it) }
            repoMapSettled = true
        }
    }

    private suspend fun draw(
        mapper: RepoMapper,
        reason: RepoMapReason,
        interrupt: Deferred<Unit>,
    ): Drawn {
        val budget = (context.repomapBudgetTokens.toLong() * BYTES_PER_TOKEN).coerceAtMost(Int.MAX_VALUE.toLong())
        val readable = readable()
        val text =
            interruptible(interrupt) { mapper.map(Workspace(setup.cwd, live.roots), budget.toInt(), readable) }
                ?: return Drawn.INTERRUPTED
        val before = live.dial { repoMap.also { repoMapSettled = true } }
        return when (text) {
            "" -> Drawn.NOTHING

            // No archive row and no event, so the cached prefix survives.
            before?.text -> Drawn.UNCHANGED

            else -> if (place(text, reason)) Drawn.PLACED else Drawn.NOT_ARCHIVED
        }
    }

    // The map opens files without a `read` the person could see, so it takes only those a `read` needs no answer for.
    // A rule may name a file either way, hence both spellings.
    private suspend fun readable(): (String) -> Boolean {
        val judge = live.judge()
        val id = CallId.new()
        return { path ->
            listOf(path, "${setup.cwd.trimEnd('/')}/$path").all { subject ->
                val input = buildJsonObject { put("path", subject) }
                judge(ToolCall(id, READ, input, Risk.READ_ONLY, subject, segments = null)) is Outcome.Allow
            }
        }
    }

    // The row exists before the event that names it, and the event before the first request that carries the text.
    private suspend fun place(
        text: String,
        reason: RepoMapReason,
    ): Boolean =
        withContext(NonCancellable) {
            val bytes = text.encodeToByteArray()
            val put = ArchivePut(live.id, CallId.new(), COMMAND, subject = null, bytes = bytes)
            val archive =
                try {
                    setup.archive.put(put)
                } catch (failure: StoreException) {
                    val why = "repo map not archived (${failure.error.describe()}); keeping what was there"
                    live.emit(Event.Notice(Level.WARN, why))
                    return@withContext false
                }
            live.emit(Event.RepoMapBuilt(archive, bytes.size.toLong(), reason))
            live.dial { repoMap = PlacedMap(archive, text) }
            true
        }

    companion object {
        /** The slash command, and the name the archive keeps the text under. */
        const val COMMAND = "repomap"
        private const val REFRESH = "refresh"
        private const val ASK = "/repomap refresh"
        private const val READ = "read"

        // What the instruction files and the memory index are budgeted by as well.
        private const val BYTES_PER_TOKEN = 4
    }
}

private fun off(budgetTokens: Int): String =
    if (budgetTokens > 0) {
        "this session cannot draw a repo map"
    } else {
        "the repo map is off; set context.repomap_budget_tokens to turn it on"
    }
