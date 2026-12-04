package cox.store

/** One memory search hit: the entry's name, its file and an excerpt. */
public data class MemoryHit(
    val name: String,
    val path: String,
    val snippet: String,
)

/** One memory entry to save. */
public data class MemoryEntry(
    val project: String,
    val name: String,
    /** The entry's file, relative to the project's memory folder. */
    val path: String,
    val kind: String,
    val body: String,
)

/**
 * Saves [entry], replacing an entry of the same name in the same project. The text row is rewritten under the
 * entry's id, so the old words stop matching and the new ones start.
 */
public suspend fun SqliteStore.memoryUpsert(entry: MemoryEntry) {
    connection.immediate { db ->
        val q = db.memoryQueries
        val now = timestamp()
        val existing = q.idFor(entry.project, entry.name).executeAsOneOrNull()
        val id =
            if (existing != null) {
                q.update(entry.path, entry.kind, now, existing)
                q.deleteText(existing)
                existing
            } else {
                q.insert(entry.project, entry.name, entry.path, entry.kind, now)
                q.lastId().executeAsOne()
            }
        q.insertText(id, entry.name, entry.body, entry.project)
    }
}

/**
 * Replaces the files entry [name] names. A search ranks an entry above an equal text match when the session touched
 * one of them; an unknown entry has nothing to link.
 */
public suspend fun SqliteStore.memorySetFiles(
    project: String,
    name: String,
    files: List<String>,
) {
    connection.immediate { db ->
        val q = db.memoryQueries
        val id = q.idFor(project, name).executeAsOneOrNull() ?: return@immediate
        q.deleteFiles(id)
        files.forEach { q.insertFile(id, it) }
    }
}

/** Memory entries matching [query], in text order. */
public suspend fun SqliteStore.memorySearch(
    query: String,
    limit: Int,
): List<MemoryHit> = memorySearchTouching(query, limit, emptyList())

/** Memory entries matching [query], with an entry naming one of the [touched] files lifted above its text rank. */
public suspend fun SqliteStore.memorySearchTouching(
    query: String,
    limit: Int,
    touched: List<String>,
): List<MemoryHit> {
    val match = sanitizeMatch(query)
    if (match.isEmpty()) return emptyList()
    return connection.use { db ->
        val q = db.memoryQueries
        if (touched.isEmpty()) {
            q.search(match, limit.toLong(), ::memoryRow).executeAsList().map { it.hit }
        } else {
            // More candidates than asked for: a linked entry below the limit in text order must get its chance.
            val rows = q.search(match, maxOf(limit, MemoryRank.CANDIDATES).toLong(), ::memoryRow).executeAsList()
            val linked = q.linked(touched).executeAsList().toSet()
            MemoryRank.fuse(rows, linked, limit).map { it.hit }
        }
    }
}

internal data class MemoryRow(
    val id: Long,
    val hit: MemoryHit,
)

private fun memoryRow(
    id: Long,
    name: String,
    path: String,
    snippet: String?,
) = MemoryRow(id, MemoryHit(name, path, snippet.orEmpty()))

/** Reciprocal-rank fusion of the text order with the file links. Pure, so it is tested without a database. */
internal object MemoryRank {
    /** The usual fusion constant: it damps rank 1's lead, so a link moves an entry past a near neighbour only. */
    private const val RRF_K = 60.0

    const val CANDIDATES = 50

    /**
     * Fuses the text list with the linked list (the same rows whose id is in [linked], in the same relative order)
     * and keeps [limit]; ties go to the lower id. The linked list is a subset of the text list on purpose: a link
     * alone never makes an unrelated entry a hit.
     */
    fun fuse(
        rows: List<MemoryRow>,
        linked: Set<Long>,
        limit: Int,
    ): List<MemoryRow> {
        var linkedRank = 0
        val scored =
            rows.mapIndexed { textRank, row ->
                var score = 1.0 / (RRF_K + textRank + 1)
                if (row.id in linked) {
                    score += 1.0 / (RRF_K + linkedRank + 1)
                    linkedRank++
                }
                score to row
            }
        return scored
            .sortedWith(compareByDescending<Pair<Double, MemoryRow>> { it.first }.thenBy { it.second.id })
            .take(limit)
            .map { it.second }
    }
}
