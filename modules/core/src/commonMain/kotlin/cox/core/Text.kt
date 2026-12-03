package cox.core

private const val WORD_SEPARATOR = '_'

/**
 * An enum constant as the archive printed it in messages: `READ_ONLY` reads `ReadOnly`. Notices and denial
 * reasons carry these names, and a model or a test that learned them must keep reading the same text.
 */
internal fun Enum<*>.titleName(): String =
    name.split(WORD_SEPARATOR).joinToString("") { word -> word.lowercase().replaceFirstChar { it.uppercase() } }
