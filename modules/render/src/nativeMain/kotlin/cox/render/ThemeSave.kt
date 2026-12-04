package cox.render

import fs.FsException
import fs.WriteOptions
import kotlinx.io.IOException
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.readString

/** Lowercase letters and digits, then also `.`, `_` and `-`, at most 64 in all. */
private val STEM = Regex("^[a-z0-9][a-z0-9._-]{0,63}$")
private const val CUSTOM = "-custom"

/**
 * Whether the theme editor may write `<themes>/<stem>.toml`: a plain lowercase file name without `..`. The name is all
 * that keeps a save inside the themes folder, so a separator, a leading dot or an absolute path is refused.
 */
public fun themeStemOk(stem: String): Boolean = STEM.matches(stem) && ".." !in stem

/**
 * Writes `<dir>/<stem>.toml` with each `(token, colour)` of [tokens] set in the [dark] or light half, starting from the
 * file already there, else from the built-in a `-custom` name was made from, so comments and other keys are kept.
 * Returns the file as it now reads. The file is replaced whole, never left half written.
 *
 * @throws ThemeFileException when [stem] is not a theme file name, a colour does not read, an edit is refused, or the
 *   file cannot be read or written.
 */
public fun saveThemeFile(
    dir: Path,
    stem: String,
    dark: Boolean,
    tokens: List<Pair<String, String>>,
): ThemeFile {
    if (!themeStemOk(stem)) throw ThemeFileException("\"$stem\" is not a theme file name")
    val path = Path(dir, "$stem$THEME_EXTENSION")
    val start = existing(path) ?: stem.takeIf { it.endsWith(CUSTOM) }?.removeSuffix(CUSTOM)?.let(BuiltInThemes::source)
    val source = tokens.fold(start.orEmpty()) { text, (token, value) -> setToken(text, token, dark, colorOf(value)) }
    val file = parseThemeFile(source)
    try {
        WriteOptions(createParent = true).write(path, source.encodeToByteArray())
    } catch (e: FsException) {
        throw ThemeFileException("could not write $path: ${e.message}", e)
    }
    return file
}

private fun colorOf(value: String): Color = parseColor(value) ?: throw ThemeFileException("\"$value\" is not a colour")

private fun existing(path: Path): String? =
    try {
        if (SystemFileSystem.exists(path)) SystemFileSystem.source(path).buffered().use { it.readString() } else null
    } catch (e: IOException) {
        throw ThemeFileException("could not read $path: ${e.message}", e)
    }
