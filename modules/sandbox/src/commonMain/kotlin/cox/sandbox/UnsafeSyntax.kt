package cox.sandbox

import cox.protocol.ToolException

private val RESERVED_NAMES = setOf("CON", "PRN", "AUX", "NUL", "CONIN$", "CONOUT$")
private val RESERVED_NUMBERED = listOf("COM", "LPT")

// Win32 also takes the superscript digits as port numbers.
private val RESERVED_DIGITS = setOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "¹", "²", "³")

private const val NUL = '\u0000'
private const val UNC_PREFIX = "\\\\"
private const val PREFIX_LENGTH = 2

/**
 * Rejects NUL, which ends a C string and would truncate the path the OS sees, and the Windows prefixes a Unix
 * workspace never means. A colon is refused only where it is Windows syntax: every colon on Windows, and a drive
 * prefix everywhere, so a Windows-shaped path accepted on Unix cannot be replayed onto a Windows checkout as a drive.
 * On Unix a colon inside a name is an ordinary character; containment is decided later whatever the name holds.
 */
internal fun rejectUnsafeSyntax(
    style: PathStyle,
    input: String,
    roots: List<String>,
) {
    val suspicious =
        NUL in input ||
            input.startsWith(UNC_PREFIX) ||
            hasDrivePrefix(input) ||
            (
                style == PathStyle.WINDOWS &&
                    (hasWindowsNamespacePrefix(input) || hasWindowsAds(input) || hasWindowsReservedName(input))
            )
    if (suspicious) throw ToolException(confined(style, input, roots))
}

/** Windows takes either slash in a namespace prefix, so a mixed pair must not become a device or UNC path. */
internal fun hasWindowsNamespacePrefix(input: String): Boolean =
    input.length >= PREFIX_LENGTH && input.take(PREFIX_LENGTH).all { it == '\\' || it == '/' }

/** On Windows any colon past the drive names an alternate data stream. */
internal fun hasWindowsAds(input: String): Boolean = ':' in input

/** A device name means the device even with an extension, and Win32 ignores spaces before the extension. */
internal fun hasWindowsReservedName(input: String): Boolean =
    input.split('/', '\\').any { part ->
        val stem = part.substringBefore('.').trimEnd(' ').asciiUppercase()
        stem in RESERVED_NAMES ||
            RESERVED_NUMBERED.any { prefix -> stem.startsWith(prefix) && stem.removePrefix(prefix) in RESERVED_DIGITS }
    }

/** `C:` alone, or `C:` and a separator. A letter, a colon and more name (`a:b.txt`) is a file name, not a drive. */
internal fun hasDrivePrefix(input: String): Boolean =
    input.length >= PREFIX_LENGTH &&
        input[0].isAsciiLetter() &&
        input[1] == ':' &&
        (input.length == PREFIX_LENGTH || input[PREFIX_LENGTH] == '\\' || input[PREFIX_LENGTH] == '/')
