package cox.memory

import cox.protocol.StoreException
import cox.store.MemoryHit
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** A candidate more similar than this to a stored fact is already known. */
public const val DEDUP_SIMILARITY: Double = 0.8

private const val DEFAULT_KIND = "fact"
private const val TRIGRAM = 3

// Dice counts the shared trigrams once for each side.
private const val SIDES = 2.0

// How much of a candidate's body is asked about besides its name; a fact's opening says what it is about.
private const val HEAD_WORDS = 8
private const val HITS_PER_QUERY = 3

/** One fact an end-of-session extraction proposes. */
public data class Candidate(
    /** Its slug. */
    public val name: String,
    /** `decision`, `fact`, `gotcha` and so on; `fact` when the model gave none. */
    public val kind: String,
    /** The fact itself, trimmed. */
    public val body: String,
)

/** Reads the extraction answer, a JSON array of `{name, type, body}`. Anything else, or any bad item, gives nothing. */
public fun parseCandidates(text: String): List<Candidate> {
    val items =
        try {
            Json.parseToJsonElement(text) as? JsonArray
        } catch (_: SerializationException) {
            null
        }
    return items.orEmpty().mapNotNull(::candidate)
}

private fun JsonElement.string(key: String): String? =
    ((this as? JsonObject)?.get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content

private fun candidate(item: JsonElement): Candidate? {
    val name = item.string("name")?.takeIf(::isValidName)
    val body = item.string("body")?.trim()?.takeIf { it.isNotEmpty() }
    val kind = item.string("type")?.let(::oneLine)?.takeIf { it.isNotEmpty() } ?: DEFAULT_KIND
    return if (name != null && body != null) Candidate(name, kind, body) else null
}

/** Dice similarity of the character trigrams of [a] and [b], letters and digits only, case ignored. */
public fun similarity(
    a: String,
    b: String,
): Double {
    val (x, y) = trigrams(a) to trigrams(b)
    return when {
        x.isEmpty() && y.isEmpty() -> 1.0
        x.isEmpty() || y.isEmpty() -> 0.0
        else -> SIDES * x.intersect(y).size / (x.size + y.size)
    }
}

private fun trigrams(text: String): Set<String> =
    text
        .lowercase()
        .filter { it.isLetterOrDigit() }
        .windowed(TRIGRAM)
        .toSet()

/**
 * Whether the store already says what [candidate] says: [search] is asked for its name and the opening of its body,
 * and any hit more similar than [DEDUP_SIMILARITY] counts. A failed search counts as no hit.
 */
public suspend fun alreadyKnown(
    candidate: Candidate,
    search: suspend (query: String, limit: Int) -> List<MemoryHit>,
): Boolean {
    val head = words(candidate.body).take(HEAD_WORDS).joinToString(" ")
    val queries = listOf(candidate.name.replace('-', ' '), head).filter { it.isNotEmpty() }
    return queries.any { query ->
        val hits =
            try {
                search(query, HITS_PER_QUERY)
            } catch (_: StoreException) {
                emptyList()
            }
        hits.any { similarity(candidate.body, it.snippet) > DEDUP_SIMILARITY }
    }
}
