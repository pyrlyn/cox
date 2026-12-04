package cox.glob

/** The UTF-8 view of pattern characters the matcher works in. */
internal object Utf8 {
    /** The number of distinct byte values. */
    const val BYTE_VALUES = 256

    private const val BYTE_MASK = 0xFF

    /** The bytes of [text] as unsigned values. */
    fun bytes(text: String): IntArray = text.encodeToByteArray().let { raw -> IntArray(raw.size) { unsigned(raw[it]) } }

    fun unsigned(byte: Byte): Int = byte.toInt() and BYTE_MASK
}
