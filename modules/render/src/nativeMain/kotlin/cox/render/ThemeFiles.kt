package cox.render

import kotlinx.io.IOException
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.readString
import kotlinx.serialization.json.JsonObject
import toml.TomlException
import toml.TomlParser
import tomlaot.TomlAotException
import tomlaot.TomlDoc
import tomlaot.TomlValue

internal const val THEME_EXTENSION: String = ".toml"
private const val TOKENS = "tokens"

// The value in `half = value` that the edit replaces.
private const val VALUE_GROUP = 3

/**
 * A theme file's TOML read into a [ThemeFile].
 *
 * @throws ThemeFileException when [text] is not TOML; an unknown token or a colour that does not read is skipped.
 */
public fun parseThemeFile(text: String): ThemeFile = ThemeFile.of(themeTree(text))

/** The themes a theme folder offers, and a warning for each file in it that could not be used. */
public data class ThemeCatalog(
    public val themes: List<Pair<String, ThemeFile>>,
    public val warnings: List<String>,
)

/**
 * The built-ins, then every `*.toml` in [dir] under its file name without the extension. A file that cannot be read
 * or parsed is left out rather than failing the list, and a missing [dir] leaves the built-ins alone: `/theme` must
 * open whatever a user's theme folder holds.
 */
public fun themeCatalog(dir: Path): List<Pair<String, ThemeFile>> = readThemeCatalog(dir).themes

/** [themeCatalog] with a warning naming each file that was left out and why, for the surface to show. */
public fun readThemeCatalog(dir: Path): ThemeCatalog {
    val names =
        try {
            if (SystemFileSystem.metadataOrNull(dir)?.isDirectory == true) SystemFileSystem.list(dir) else emptyList()
        } catch (e: IOException) {
            return ThemeCatalog(BuiltInThemes.all(), listOf("theme folder $dir not read: ${e.message}"))
        }
    val warnings = mutableListOf<String>()
    val users =
        names
            .filter { it.name.endsWith(THEME_EXTENSION) }
            .sortedBy { it.name }
            .mapNotNull { path ->
                userTheme(path)
                    .onFailure { warnings += "theme file $path skipped: ${it.message}" }
                    .getOrNull()
                    ?.let { path.name.removeSuffix(THEME_EXTENSION) to it }
            }
    return ThemeCatalog(BuiltInThemes.all() + users, warnings)
}

private fun userTheme(path: Path): Result<ThemeFile> =
    try {
        Result.success(parseThemeFile(SystemFileSystem.source(path).buffered().use { it.readString() }))
    } catch (e: IOException) {
        Result.failure(e)
    } catch (e: ThemeFileException) {
        Result.failure(e)
    }

/**
 * [source] with the [dark] or light half of [token] set to [color], every other line kept byte for byte, comments
 * included: `/theme` writes a pick back into the user's own file. A token missing from `[tokens]` is added as an
 * inline table, the form the built-ins use.
 *
 * @throws ThemeFileException when [source] is not TOML, [token] is unknown, or `tokens` or the token is not a table.
 */
public fun setToken(
    source: String,
    token: String,
    dark: Boolean,
    color: Color,
): String {
    val key = ThemeToken.of(token)?.key ?: throw ThemeFileException("unknown token `$token`")
    requireTables(themeTree(source), key)
    val out =
        try {
            edited(source, key, if (dark) "dark" else "light", formatColor(color))
        } catch (e: TomlAotException) {
            throw ThemeFileException(e.message ?: "`$TOKENS` cannot be edited", e)
        }
    // The editor writes text it does not validate, so an edit that broke the file is refused, not written.
    themeTree(out)
    return out
}

private fun edited(
    source: String,
    key: String,
    half: String,
    value: String,
): String {
    val doc = TomlDoc.parse(source)
    val own = doc.table("$TOKENS.$key")
    if (own != null) {
        own[half] = TomlValue.Str(value)
    } else {
        val tokens = doc.ensureTable(TOKENS)
        val inline = (tokens[key] as? TomlValue.Raw)?.text
        tokens[key] =
            TomlValue.Raw(inline?.let { withHalf(it, half, value) } ?: "{ $half = ${TomlValue.quote(value)} }")
    }
    return doc.toString()
}

/** The inline table [inline] with [half] set to [value], replaced where it is written or added before the `}`. */
private fun withHalf(
    inline: String,
    half: String,
    value: String,
): String {
    val quoted = TomlValue.quote(value)
    val written = Regex("""(^\{|,)(\s*$half\s*=\s*)("[^"]*"|'[^']*'|[^,}\s]+)""")
    val range =
        written
            .find(inline)
            ?.groups
            ?.get(VALUE_GROUP)
            ?.range
    if (range != null) return inline.replaceRange(range, quoted)
    val body =
        inline
            .trim()
            .removePrefix("{")
            .removeSuffix("}")
            .trim()
    return if (body.isEmpty()) "{ $half = $quoted }" else "{ $body, $half = $quoted }"
}

/**
 * `tokens` and its [key] are tables or absent: anything else is the user's own value, which an edit must not
 * clobber.
 */
private fun requireTables(
    tree: JsonObject,
    key: String,
) {
    val tokens = tree[TOKENS]
    val bad =
        when {
            tokens != null && tokens !is JsonObject -> TOKENS
            tokens?.get(key)?.let { it !is JsonObject } == true -> key
            else -> null
        }
    if (bad != null) throw ThemeFileException("`$bad` is not a table")
}

private fun themeTree(text: String): JsonObject =
    try {
        TomlParser.parse(text)
    } catch (e: TomlException) {
        throw ThemeFileException(e.message ?: "not TOML", e)
    }
