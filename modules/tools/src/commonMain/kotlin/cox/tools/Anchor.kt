package cox.tools

import cox.protocol.debugQuote
import cox.protocol.denied
import cox.protocol.field
import cox.protocol.stringOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import org.kotlincrypto.hash.sha2.SHA256

// Content-hash line anchors: `read` prints `N:abc→line` and `edit` takes ops that name a line by that anchor instead
// of quoting it. Both tools hash through here, so the two cannot drift apart.
//
// The hash is a three-letter code (26^3 buckets) of the line with its whitespace collapsed: re-indenting a line keeps
// its anchor while a change to its content almost always breaks it. A collision lets a changed line through about
// once in 17,576 edits, the same cost as `old` matching the wrong text, and the archived pre-image undoes it.

private const val LETTERS = 26
private const val BUCKETS = LETTERS * LETTERS * LETTERS
private const val HASH_LENGTH = 3
private const val BYTE_MASK = 0xFF
private const val BITS_PER_BYTE = 8
private const val PREFIX_BYTES = 4
private val WORD_GAP = " ".encodeToByteArray()

/** One anchored edit. [content] may span lines; an empty one deletes the line ([Replace]) or adds nothing. */
internal sealed interface AnchorOp {
    val anchor: String
    val content: String

    /** Put [content] in place of the anchored line. */
    data class Replace(
        override val anchor: String,
        override val content: String,
    ) : AnchorOp

    /** Put [content] after the anchored line. */
    data class InsertAfter(
        override val anchor: String,
        override val content: String,
    ) : AnchorOp
}

/** The three-letter code of [line], blind to how its whitespace is laid out. */
internal fun lineHash(line: String): String {
    val digest = SHA256()
    words(line).forEachIndexed { index, word ->
        if (index > 0) digest.update(WORD_GAP)
        digest.update(word.encodeToByteArray())
    }
    val bytes = digest.digest()
    // The first four bytes as an unsigned big-endian number.
    var prefix = 0L
    for (i in 0 until PREFIX_BYTES) prefix = (prefix shl BITS_PER_BYTE) or (bytes[i].toLong() and BYTE_MASK.toLong())
    val n = (prefix % BUCKETS).toInt()
    return charArrayOf('a' + n / (LETTERS * LETTERS), 'a' + n / LETTERS % LETTERS, 'a' + n % LETTERS).concatToString()
}

/** `N:abc→line` for the 1-based line number [n]. */
internal fun renderAnchor(
    n: Int,
    line: String,
): String = "$n:${lineHash(line)}→$line"

/** The 1-based line and the hash an anchor names; anything but the printed `N:abc` shape is refused. */
internal fun parseAnchor(anchor: String): Pair<Int, String> {
    val n = anchor.substringBefore(':', "").toIntOrNull()
    val hash = anchor.substringAfter(':', "")
    val wellFormed = n != null && n > 0 && hash.length == HASH_LENGTH && hash.all { it in 'a'..'z' }
    if (!wellFormed) {
        throw denied(
            "malformed anchor ${debugQuote(anchor)}; expected `N:abc` as printed by `read` with `anchors: true`",
        )
    }
    return n to hash
}

/** The `ops` member of an `edit` input. Every shape error is one `invalid ops:` message, as serde phrased it. */
internal fun parseOps(ops: JsonElement): List<AnchorOp> {
    val items = ops as? JsonArray ?: throw invalidOps("invalid type: expected a sequence")
    return items.map(::parseOp)
}

private fun parseOp(item: JsonElement): AnchorOp {
    if (item !is JsonObject) throw invalidOps("invalid type: expected internally tagged enum Op")
    val tag = item.member("op")
    val anchor = item.member("anchor")
    val content = item.member("content")
    return when (tag) {
        "replace" -> AnchorOp.Replace(anchor, content)
        "insert_after" -> AnchorOp.InsertAfter(anchor, content)
        else -> throw invalidOps("unknown variant `$tag`, expected `replace` or `insert_after`")
    }
}

private fun JsonElement.member(name: String): String =
    stringOrNull(name) ?: throw invalidOps(
        if (field(name) == null) "missing field `$name`" else "invalid type for `$name`: expected a string",
    )

private fun invalidOps(why: String) = denied("invalid ops: $why")
