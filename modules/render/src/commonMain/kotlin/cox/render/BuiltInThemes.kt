package cox.render

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

/**
 * The themes cox ships, so `/theme` has something to offer with an empty `~/.cox/themes/`. Each is read from its
 * JSON twin, which runs on every target; its TOML is kept for an edit to start from.
 */
public object BuiltInThemes {
    /** The built-ins in the order `/theme` lists them. */
    public val NAMES: List<String> =
        listOf("cox-dark", "cox-light", "cox-dark-daltonized", "cox-light-daltonized", "system")

    /** The TOML of the built-in [name], or null for any other name. */
    public fun source(name: String): String? = if (name in NAMES) BuiltInThemeData.files["$name.toml"] else null

    /** Every built-in, parsed, in [NAMES] order. */
    public fun all(): List<Pair<String, ThemeFile>> =
        NAMES.map { name ->
            val twin = BuiltInThemeData.files.getValue("$name.json")
            name to ThemeFile.of(Json.parseToJsonElement(twin).jsonObject)
        }
}
