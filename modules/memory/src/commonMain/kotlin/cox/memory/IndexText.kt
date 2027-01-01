package cox.memory

import kotlinx.io.files.Path

private const val HEADER = "Memory index:\n"

// The archive budgeted the memory index by bytes over four, not by the request estimate of `:tokens`; its budget
// tests pin this rule, and a cheaper overestimate only keeps the index a little shorter.
private const val BYTES_PER_TOKEN = 4

/** The rough token count the memory budget is spent in: UTF-8 bytes over four, plus one. */
public fun estimateTokens(text: String): Int = text.encodeToByteArray().size / BYTES_PER_TOKEN + 1

private fun entryLine(entry: Entry): String = "- ${entry.name}: ${entry.description}\n"

private fun moreLine(left: Int): String = "… $left more; memory_search to read them\n"

/**
 * The index text for the system prompt: whole entries, in order, as many as fit under [budgetTokens]. Descriptions
 * only; a fact's body stays out. When the budget stops the list short, the text ends with a line naming how many
 * were left out, and that line is paid for like an entry, taking the place of the last one kept if it must.
 */
public fun indexText(
    entries: List<Entry>,
    budgetTokens: Int,
): String {
    // A zero budget has always been the bare header: the allowance was never spent, so no "more" line either.
    if (budgetTokens == 0) return HEADER
    val kept = ArrayList<String>()
    for (entry in entries) {
        val line = entryLine(entry)
        if (cost(kept) + estimateTokens(line) > budgetTokens) break
        kept += line
    }
    return if (kept.size == entries.size) HEADER + kept.joinToString("") else withMore(kept, entries.size, budgetTokens)
}

/**
 * The index of the facts in [dir] as the system prompt carries it: [indexText] under [budgetTokens], or empty when
 * there is no fact or the budget holds no more than one line, so that a header alone never costs a token.
 */
public fun promptIndex(
    dir: Path,
    budgetTokens: Int,
): String {
    if (budgetTokens == 0) return ""
    val text = indexText(listFacts(dir), budgetTokens)
    return if (text.trimEnd().contains('\n')) text else ""
}

// The "more" line can be longer than the entry it replaces, so entries are peeled until it fits; when even the
// header and the line are over budget, the line alone is the result.
private fun withMore(
    kept: List<String>,
    total: Int,
    budgetTokens: Int,
): String {
    var shown = kept.size

    fun fits() = cost(kept.take(shown)) + estimateTokens(moreLine(total - shown)) <= budgetTokens
    while (shown > 0 && !fits()) shown--
    val more = moreLine(total - shown)
    return if (fits()) HEADER + kept.take(shown).joinToString("") + more else more
}

private fun cost(kept: List<String>): Int = estimateTokens(HEADER + kept.joinToString(""))
