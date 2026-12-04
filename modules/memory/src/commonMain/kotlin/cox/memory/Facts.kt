package cox.memory

import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem

/** The index file listing every fact. */
public const val INDEX_NAME: String = "MEMORY.md"

private const val INDEX_TITLE = "# Memory"
private const val FACT_SUFFIX = ".md"
private const val FENCE = "---"
private const val NAME_KEY = "name:"
private const val DESCRIPTION_KEY = "description:"
private const val MAX_NAME_LENGTH = 64

/** One index entry: what the system prompt carries per fact. */
public data class Entry(
    /** The fact's slug, its file stem. */
    public val name: String,
    /** One line. */
    public val description: String,
)

/** A fact file split at its front matter. */
public data class FactText(
    /** The `name:` of the front matter when it is a valid slug. */
    public val name: String?,
    /** The `description:` of the front matter, on one line. */
    public val description: String?,
    /** Everything after the front matter, trimmed; the whole text when there is none. */
    public val body: String,
)

/** Fact names are file stems and store keys, so they stay machine-shaped: `[a-z0-9-]`, 1 to 64 characters. */
public fun isValidName(name: String): Boolean =
    name.isNotEmpty() && name.length <= MAX_NAME_LENGTH && name.all { it in 'a'..'z' || it in '0'..'9' || it == '-' }

/** The file of fact [name], relative to the memory folder. */
public fun factFile(name: String): String = "$name$FACT_SUFFIX"

/** [text] on one line, runs of whitespace collapsed to one space. */
public fun oneLine(text: String): String = words(text).joinToString(" ")

/**
 * Writes fact [name] and rebuilds the index from the folder, so two saves at once can only delay an entry, never
 * corrupt the index. Returns the fact's file, relative to [dir].
 */
public fun saveFact(
    dir: Path,
    name: String,
    description: String,
    kind: String,
    body: String,
): String {
    require(isValidName(name)) { "invalid memory name \"$name\": use [a-z0-9-]" }
    SystemFileSystem.createDirectories(dir)
    val text = "$FENCE\nname: $name\ndescription: ${oneLine(
        description,
    )}\ntype: ${oneLine(kind)}\n$FENCE\n${body.trim()}"
    writeText(Path(dir, factFile(name)), text)
    rebuildIndex(dir)
    return factFile(name)
}

/** Rewrites the index from the facts on disk; returns how many it lists. */
public fun rebuildIndex(dir: Path): Int {
    val entries = listFacts(dir)
    val lines = entries.joinToString("") { "- [${it.name}](${factFile(it.name)}) — ${it.description}\n" }
    writeText(Path(dir, INDEX_NAME), "$INDEX_TITLE\n$lines")
    return entries.size
}

/**
 * Every readable fact in [dir] that has a name and a description, sorted by name. A broken file is skipped and left
 * alone for the person to repair.
 */
public fun listFacts(dir: Path): List<Entry> =
    factPaths(dir)
        .mapNotNull { path ->
            val fact = readTextOrNull(path)?.let(::splitFact) ?: return@mapNotNull null
            val name = fact.name ?: return@mapNotNull null
            fact.description?.let { Entry(name, it) }
        }.sortedBy { it.name }

/** The index read back; a missing index is empty. */
public fun loadIndex(dir: Path): List<Entry> =
    readTextOrNull(Path(dir, INDEX_NAME))
        .orEmpty()
        .lineSequence()
        .mapNotNull(::indexLine)
        .toList()

private fun indexLine(line: String): Entry? {
    val rest = line.removePrefix("- [").takeIf { it != line } ?: return null
    val name = rest.substringBefore("](", "")
    val description = rest.substringAfter(") — ", "")
    return Entry(name, description).takeIf { isValidName(name) && rest.contains(") — ") }
}

/**
 * Splits `---` front matter from the body. The keys are read by prefix, without a YAML parser: [saveFact] writes
 * the format, and a fact edited by hand still reads as long as it keeps `name:` on a line of its own.
 */
public fun splitFact(text: String): FactText {
    val lines = text.lines()
    val close = lines.drop(1).indexOf(FENCE) + 1
    if (lines.firstOrNull() != FENCE || close == 0) return FactText(null, null, text.trim())
    val header = lines.subList(1, close)

    fun value(key: String) = header.firstOrNull { it.startsWith(key) }?.removePrefix(key)?.trim()
    return FactText(
        name = value(NAME_KEY)?.takeIf(::isValidName),
        description = value(DESCRIPTION_KEY)?.let(::oneLine),
        body = lines.drop(close + 1).joinToString("\n").trim(),
    )
}
