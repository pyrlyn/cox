package cox.sandbox

/**
 * How the filesystem a [PathProbe] describes spells and compares paths. Common code cannot ask which system it runs
 * on, so the probe says it.
 */
public enum class PathStyle {
    /** `/` separates components, and names compare exactly. */
    POSIX,

    /** `/` and `\` both separate, a drive letter may lead, and names compare with ASCII case folding. */
    WINDOWS,
}

/** The root directory token in a component list; no name can contain a separator, so it cannot clash. */
internal const val ROOT: String = "/"

/** A drive prefix is a letter and a colon. */
private const val DRIVE_LENGTH = 2

internal const val CURRENT: String = "."
internal const val PARENT: String = ".."

internal fun PathStyle.isDrive(token: String): Boolean =
    this == PathStyle.WINDOWS && token.length == DRIVE_LENGTH && token[0].isAsciiLetter() && token[1] == ':'

internal fun PathStyle.isSeparator(c: Char): Boolean = c == '/' || (this == PathStyle.WINDOWS && c == '\\')

// Path syntax is public as extensions of PathStyle, so a tool, platform code and the test doubles split, join and
// compare paths exactly as confine does instead of each growing its own idea of what a path means.

/**
 * The components of [path]: an optional drive, the root as `/`, then the names. Repeated separators, a trailing
 * separator and every `.` but a leading one vanish; `..` stays, because only the filesystem knows what it means
 * after a symlink.
 */
public fun PathStyle.components(path: String): List<String> {
    val out = mutableListOf<String>()
    var rest = path
    if (isDrive(path.take(DRIVE_LENGTH))) {
        out += path.take(DRIVE_LENGTH)
        rest = path.drop(DRIVE_LENGTH)
    }
    if (rest.isNotEmpty() && isSeparator(rest[0])) out += ROOT
    val names = if (this == PathStyle.WINDOWS) rest.split('/', '\\') else rest.split('/')
    names.forEachIndexed { index, name ->
        val leadingDot = name == CURRENT && index == 0 && out.isEmpty()
        if (name.isNotEmpty() && (name != CURRENT || leadingDot)) out += name
    }
    return out
}

/** How many leading [components] are the drive and the root rather than names. */
public fun PathStyle.rootLength(components: List<String>): Int {
    var length = 0
    if (components.isNotEmpty() && isDrive(components[0])) length++
    if (components.size > length && components[length] == ROOT) length++
    return length
}

/** The path [components] spell, always with `/` separators. */
public fun PathStyle.render(components: List<String>): String =
    buildString {
        var separate = false
        components.forEachIndexed { index, part ->
            val prefix = part == ROOT || (index == 0 && isDrive(part))
            if (separate && !prefix) append('/')
            append(part)
            separate = !prefix
        }
    }

/**
 * The spelling under which two paths name the same entry on this filesystem: the components rendered again, ASCII
 * upper-cased on Windows. Fit for a map key; it resolves nothing, so `a/../b` and `b` keep different keys.
 */
public fun PathStyle.comparisonKey(path: String): String {
    val rendered = render(components(path))
    return if (this == PathStyle.WINDOWS) rendered.asciiUppercase() else rendered
}
