package cox.core

private const val WORD_SEPARATOR = '_'
private const val KIB = 1024

/**
 * An enum constant as the archive printed it in messages: `READ_ONLY` reads `ReadOnly`. Notices and denial
 * reasons carry these names, and a model or a test that learned them must keep reading the same text.
 */
internal fun Enum<*>.titleName(): String =
    name.split(WORD_SEPARATOR).joinToString("") { word -> word.lowercase().replaceFirstChar { it.uppercase() } }

/** How long [text] is on the wire. */
internal fun utf8Bytes(text: String): Int = text.encodeToByteArray().size

/** [bytes] in whole KiB, rounded up, as the markers for archived text say it. */
internal fun kib(bytes: Long): Long = (bytes + KIB - 1) / KIB
