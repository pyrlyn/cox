package cox.cli

import cox.protocol.Event
import cox.protocol.SessionId
import cox.store.SqliteStore
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.readString

// What the end-to-end tests read back from a scratch home after `cox` lines ran in it: the sessions, their events
// and their rollout text.

/** Every session stored in this home, oldest id first. */
internal fun Scratch.sessions(): List<SessionId> =
    Path(home, "sessions").let { dir ->
        if (!SystemFileSystem.exists(dir)) return emptyList()
        SystemFileSystem
            .list(dir)
            .map { it.name.substringBefore('.') }
            .distinct()
            .sorted()
            .map(::SessionId)
    }

/** [read] over this home's store and its sessions; the store is closed after. */
internal fun <T> Scratch.stored(read: suspend (SqliteStore, List<SessionId>) -> T): T =
    runBlockingTest {
        val store = SqliteStore.open(home)
        try {
            read(store, sessions())
        } finally {
            store.close()
        }
    }

/** Every event of every session in this home. */
internal fun Scratch.events(): List<Event> = stored { store, ids -> ids.flatMap { store.rolloutRead(it).events } }

/** The text of every notice in this home's sessions, in order. */
internal fun Scratch.notices(): List<String> = events().filterIsInstance<Event.Notice>().map { it.text }

/** The rollouts as the text a key could leak into. */
internal fun Scratch.rolloutText(): String =
    sessions().joinToString("\n") {
        SystemFileSystem.source(Path(home, "sessions", "${it.value}.jsonl")).buffered().use { source ->
            source.readString()
        }
    }
