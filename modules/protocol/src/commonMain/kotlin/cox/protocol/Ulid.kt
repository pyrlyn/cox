package cox.protocol

import kotlin.random.Random
import kotlin.time.Clock

/**
 * ULID generation and validation, in one place so every id type shares it. The wire form is the 26-character
 * Crockford base32 string: 10 characters of millisecond timestamp, then 16 of randomness, so ids sort by time.
 */
internal object Ulid {
    private const val ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"
    private const val BITS_PER_CHAR = 5
    private const val CHAR_MASK = 31
    private const val ALPHABET_SIZE = 32
    private const val TIME_CHARS = 10
    private const val RANDOM_CHARS = 16

    // The first character carries only 3 bits of the 48-bit timestamp, so it is never above 7.
    private val PATTERN = Regex("^[0-7][0-9A-HJKMNP-TV-Z]{25}$")

    fun isValid(text: String): Boolean = PATTERN.matches(text)

    fun require(
        text: String,
        kind: String,
    ) {
        require(isValid(text)) { "$kind must be a 26-character ULID: \"$text\"" }
    }

    fun generate(): String {
        val millis = Clock.System.now().toEpochMilliseconds()
        return buildString(TIME_CHARS + RANDOM_CHARS) {
            for (index in TIME_CHARS - 1 downTo 0) {
                append(ALPHABET[((millis shr (index * BITS_PER_CHAR)) and CHAR_MASK.toLong()).toInt()])
            }
            repeat(RANDOM_CHARS) { append(ALPHABET[Random.nextInt(ALPHABET_SIZE)]) }
        }
    }
}
