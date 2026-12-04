package cox.glob

/**
 * The bytes a character class takes. The archive matched paths as bytes, and a class takes one byte: an ASCII
 * class means what it says, while a character of several UTF-8 bytes contributes each of its bytes, and a range
 * joins the last byte of its start to the first byte of its end. Odd as that is for non-ASCII classes, it is what
 * every rule written for the archive was matched with.
 */
internal object ClassBytes {
    fun of(token: Token.Class): BooleanArray {
        val bytes = BooleanArray(Utf8.BYTE_VALUES)
        for ((start, end) in token.ranges) {
            val first = Utf8.bytes(start)
            val last = Utf8.bytes(end)
            // The parser already refused a range that runs backwards, and a continuation byte always sorts below
            // a lead byte, so the joined byte range never runs backwards either.
            val single = start == end
            val taken = if (single) first.toList() else first.dropLast(1) + (first.last()..last.first()) + last.drop(1)
            taken.forEach { bytes[it] = true }
        }
        return if (token.negated) BooleanArray(bytes.size) { !bytes[it] } else bytes
    }
}
