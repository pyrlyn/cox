package cox.glob

/** The unsigned value of a byte, for an order that does not depend on the platform's byte signedness. */
private const val BYTE_MASK = 0xFF

/**
 * Strings compared in the byte order of their UTF-8 encoding, which is code point order. A directory listing is
 * sorted by it so a walk visits entries in the same order on every target, and a list the archive sorted as Rust
 * strings keeps its order; `String.compareTo` compares UTF-16 units, which puts characters beyond the Basic
 * Multilingual Plane in a different place.
 */
public object Utf8Order : Comparator<String> {
    override fun compare(
        a: String,
        b: String,
    ): Int {
        val left = a.encodeToByteArray()
        val right = b.encodeToByteArray()
        val shared = minOf(left.size, right.size)
        val differ = (0 until shared).firstOrNull { left[it] != right[it] }
        return if (differ == null) {
            left.size.compareTo(right.size)
        } else {
            (left[differ].toInt() and BYTE_MASK).compareTo(right[differ].toInt() and BYTE_MASK)
        }
    }
}
