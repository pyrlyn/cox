package cox.sandbox

// Win32 folds only ASCII when it compares or matches path names; Kotlin's own case functions follow Unicode, which
// would call names equal that Windows keeps apart.

internal fun Char.isAsciiLetter(): Boolean = this in 'a'..'z' || this in 'A'..'Z'

private fun Char.asciiUpper(): Char = if (this in 'a'..'z') this - ('a' - 'A') else this

internal fun String.asciiUppercase(): String = buildString { this@asciiUppercase.forEach { append(it.asciiUpper()) } }

internal fun String.equalsIgnoringAsciiCase(other: String): Boolean =
    length == other.length && indices.all { this[it].asciiUpper() == other[it].asciiUpper() }
