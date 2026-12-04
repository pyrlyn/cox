package cox.memory

import cox.protocol.Event
import cox.protocol.StoreException
import cox.protocol.ToolCx
import cox.protocol.ToolException
import cox.sandbox.ConfinedFiles
import cox.sandbox.EntryKind
import cox.store.SqliteStore

// The tools whose subject is the one file they read or change: their calls in the rollout are what "touched in this
// session" means.
private val FILE_TOOLS = setOf("read", "edit", "write")

// A long body costs a bounded number of filesystem checks.
private const val MAX_LINK_CANDIDATES = 64

// `src/a.rs:42` and "`src/a.rs`," both name `src/a.rs`.
private const val TOKEN_WRAPPING = "`'\"()[]{}<>,;!?"
private const val LINE_MARK = ':'

/** The words of [text]: runs of anything but whitespace. */
internal fun words(text: String): List<String> = text.split(Regex("\\s+")).filter { it.isNotEmpty() }

/**
 * The files [body] names that exist under the call's workspace, as confined paths. Every word goes through the tools'
 * confinement, so a fact cannot link a file outside the roots by naming it.
 */
internal suspend fun linkedFiles(
    files: ConfinedFiles,
    body: String,
    cx: ToolCx,
): List<String> =
    words(body)
        .take(MAX_LINK_CANDIDATES)
        .map { it.trim { c -> c in TOKEN_WRAPPING }.substringBefore(LINE_MARK).trimEnd('.') }
        .filter { '/' in it || '.' in it }
        .mapNotNull { token -> confinedFile(files, cx, token) }
        .distinct()

private suspend fun confinedFile(
    files: ConfinedFiles,
    cx: ToolCx,
    token: String,
): String? =
    try {
        val roots = cx.workspace.roots
        files.confine(roots, cx.workspace.cwd, token).takeIf { files.info(roots, it).kind == EntryKind.FILE }
    } catch (_: ToolException) {
        null
    }

/**
 * The files this session read or changed, from its own rollout. A rollout that cannot be read gives none: a broken
 * index costs the ranking, never the search.
 */
internal suspend fun touchedFiles(
    store: SqliteStore,
    files: ConfinedFiles,
    cx: ToolCx,
): List<String> {
    val events =
        try {
            store.rolloutRead(cx.session).events
        } catch (_: StoreException) {
            emptyList()
        }
    return events
        .filterIsInstance<Event.ToolCallRequested>()
        .filter { it.call.name in FILE_TOOLS }
        .mapNotNull {
            try {
                files.confine(cx.workspace.roots, cx.workspace.cwd, it.call.subject)
            } catch (_: ToolException) {
                null
            }
        }.distinct()
}
