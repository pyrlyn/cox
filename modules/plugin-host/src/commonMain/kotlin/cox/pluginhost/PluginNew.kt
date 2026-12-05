package cox.pluginhost

import cox.pluginapi.isPluginId
import cox.protocol.debugQuote

/** One file of a fresh plugin package, [path] relative to the package root. */
public data class ScaffoldFile(
    val path: String,
    val content: String,
)

/** `/plugin new`'s language: every one has a template. */
public enum class PluginLang {
    /** The reference language: the full ABI, every capability. */
    RUST,

    /** TinyGo `wasip1` over the Go SDK. */
    GO,

    /** Kotlin/Wasm `wasmWasi` over the Kotlin PDK. */
    KOTLIN,

    /** An `[[mcp]]` stdio server only: Dart cannot emit a wasm module extism loads. */
    DART,
    ;

    /** The name `--lang` and the picker use. */
    public val word: String get() = name.lowercase()
}

/** `--with`: one entry per capability a template has a block for. */
public enum class NewCapability {
    STATUS,
    PANEL,
    COMMAND,
    KEY,
    RENDERER,
    HOOK,
    EVENT,
    TOOL,
    PROVIDER,
    MODELS,
    MCP,
    ;

    public val word: String get() = name.lowercase()
}

/** Why a package could not be scaffolded or written, worded for the user. */
public class PluginNewException(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

/**
 * The files a fresh plugin package [name] in [lang] needs, with the stubs for [with] (the archive's `plugin_new.rs`,
 * PL§13). Pure: nothing is read or written, so a caller can refuse a name before touching disk.
 *
 * In the Rust, Go and Kotlin templates a capability block sits between a `cox:with=<cap>[,<cap>...]` line and a
 * `cox:end` line and is kept only when one of its capabilities was chosen, the one mechanism that keeps
 * `plugin.toml`'s capabilities, the stub exports and their registration from drifting apart.
 */
public fun scaffold(
    name: String,
    lang: PluginLang,
    with: List<NewCapability>,
): List<ScaffoldFile> {
    if (!isPluginId(name)) throw PluginNewException("plugin name ${debugQuote(name)} must match $ID_RULE (PL§2)")
    val crateName = name.replace('-', '_')
    val chosen = with.distinct().sorted()
    val summary = if (chosen.isEmpty()) "no extra capabilities" else chosen.joinToString(", ") { it.word }
    val values = mapOf("id" to name, "crate_name" to crateName, "with_summary" to summary)
    if (lang == PluginLang.DART) {
        chosen.firstOrNull { it != NewCapability.TOOL && it != NewCapability.MCP }?.let { bad ->
            throw PluginNewException(
                "--lang dart only supports --with tool,mcp: ${bad.word} needs a wasm export, and dart cannot emit " +
                    "a wasm module extism can load; its only capability is an [[mcp]] stdio server",
            )
        }
        val dart = values + ("class_name" to pascalCase(crateName))
        return files(lang).map { (path, template) -> ScaffoldFile(path, substitute(template, dart)) }
    }
    return files(lang).map { (path, template) -> ScaffoldFile(path, substitute(blocks(template, chosen), values)) }
}

/**
 * [scaffold] from the words a command line or the picker gives: the one place a language or capability word becomes
 * its type, so an unknown one is refused here with the words it was given.
 */
public fun scaffold(
    name: String,
    lang: String,
    with: List<String>,
): List<ScaffoldFile> {
    val language =
        PluginLang.entries.firstOrNull { it.word.equals(lang, ignoreCase = true) }
            ?: throw PluginNewException("unknown plugin language ${debugQuote(lang)}")
    val capabilities =
        with.map { word ->
            capability(word)
                ?: throw PluginNewException(
                    "unknown capability in --with: ${with.joinToString(", ", "[", "]", transform = ::debugQuote)}",
                )
        }
    return scaffold(name, language, capabilities)
}

private const val ID_RULE = "^[a-z][a-z0-9-]{1,23}$"
private const val WITH_MARK = "cox:with="
private const val END_MARK = "cox:end"
private const val TEMPLATE_SUFFIX = ".tmpl"

private fun capability(word: String): NewCapability? =
    NewCapability.entries.firstOrNull { it.word.equals(word, ignoreCase = true) }

// The archive's write order per language; a template's path is its target's plus `.tmpl`, and `.gitignore` is
// shipped as `gitignore` so the template folder itself is not ignored.
private val ORDER: Map<PluginLang, List<String>> =
    mapOf(
        PluginLang.RUST to
            listOf("Cargo.toml", "plugin.toml", "src/lib.rs", "tests/smoke.rs", "justfile", "README.md", ".gitignore"),
        PluginLang.GO to
            listOf("go.mod", "plugin.toml", "main.go", "smoke_test.go", "justfile", "README.md", ".gitignore"),
        PluginLang.KOTLIN to
            listOf(
                "settings.gradle.kts",
                "build.gradle.kts",
                "gradle.properties",
                "plugin.toml",
                "src/wasmWasiMain/kotlin/Main.kt",
                "justfile",
                "README.md",
                ".gitignore",
            ),
        PluginLang.DART to
            listOf(
                "pubspec.yaml",
                "plugin.toml",
                "bin/server.dart",
                "test/smoke_test.dart",
                "justfile",
                "README.md",
                ".gitignore",
            ),
    )

private fun files(lang: PluginLang): List<Pair<String, String>> =
    ORDER.getValue(lang).map { path ->
        val key = "${lang.word}/${path.removePrefix(".")}$TEMPLATE_SUFFIX"
        path to checkNotNull(PluginTemplateData.files[key]) { "no template $key" }
    }

// A stack, not a flag: a template nests blocks (Rust's `render` keeps a `status` and a `panel` arm inside its own
// `status,panel` block), so an end closes only its own mark, and a line is dropped while any open block skips.
private fun blocks(
    template: String,
    with: List<NewCapability>,
): String {
    val skipping = ArrayList<Boolean>()
    val out = StringBuilder()
    for (line in lines(template)) {
        val mark = line.indexOf(WITH_MARK)
        when {
            mark >= 0 -> {
                val names =
                    line
                        .substring(mark + WITH_MARK.length)
                        .trim()
                        .split(Regex("\\s+"))
                        .first()
                skipping += names.split(',').none { capability(it) in with }
            }

            END_MARK in line -> {
                skipping.removeLastOrNull()
            }

            true !in skipping -> {
                out.append(line).append('\n')
            }
        }
    }
    return out.toString()
}

// As Rust's `str::lines`: no empty last line after a final line end, and a `\r` before a line end dropped.
private fun lines(text: String): List<String> =
    if (text.isEmpty()) emptyList() else text.removeSuffix("\n").split('\n').map { it.removeSuffix("\r") }

private fun substitute(
    template: String,
    values: Map<String, String>,
): String = values.entries.fold(template) { text, (key, value) -> text.replace("{{$key}}", value) }

// Dart wants an UpperCamelCase class name; an id's `-` is already `_` here.
private fun pascalCase(snake: String): String =
    snake.split('_').filter { it.isNotEmpty() }.joinToString("") { part -> part.replaceFirstChar { it.uppercase() } }
