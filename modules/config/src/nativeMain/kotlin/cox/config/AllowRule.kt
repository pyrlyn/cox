package cox.config

import fs.FileLock
import fs.canon
import fs.createDirAll
import kotlinx.io.files.Path
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import tomlaot.TomlDoc
import tomlaot.TomlTable
import tomlaot.TomlValue
import kotlin.time.Duration.Companion.seconds

// The rule an approval prompt saves for good, appended to the user's `permissions.allow`.

private const val ALLOW = "permissions.allow"
private const val PERMISSIONS = "permissions"
private const val LOCK_WAIT_SECONDS = 30
private val LOCK_WAIT = LOCK_WAIT_SECONDS.seconds

/**
 * Adds [rule] to `permissions.allow` in the file at [path]; `false` when the rule is already there. It runs at an
 * approval prompt while other sessions may do the same, so the read-edit-write holds a lock on a sibling file
 * (the rename swaps the config's inode, so a lock on the config itself would guard nothing) and the new contents
 * land through a temp file and a rename. A symbolic link at [path], as a dotfiles setup makes, is kept.
 *
 * @throws ConfigException when the file is not TOML, `permissions.allow` is not an array, or the lock stays taken.
 */
public fun appendAllowRule(
    path: Path,
    rule: String,
): Boolean = oneAtATime { appendTo(path, rule) }

private fun appendTo(
    path: Path,
    rule: String,
): Boolean {
    val target = canon(path)
    val folder = target.parent ?: Path(".")
    writing(target) { createDirAll(folder) }
    val lock =
        writing(target) { FileLock.exclusive(Path(folder, ".${target.name}.lock").toString(), LOCK_WAIT) }
            ?: throw ConfigException(ALLOW, "$target is locked by another cox")
    return lock.use { appendLocked(target, rule) }
}

private fun appendLocked(
    target: Path,
    rule: String,
): Boolean {
    val existing = readTextOrNull(target).orEmpty()
    val rules =
        when (val current = parseToml(existing, target.toString()).at(dotted(ALLOW))) {
            null -> JsonArray(emptyList())
            is JsonArray -> current
            else -> throw ConfigException(ALLOW, "`$ALLOW` is not an array")
        }
    if (rules.any { it is JsonPrimitive && it.isString && it.content == rule }) return false
    val doc = TomlDoc.parse(existing)
    editing(ALLOW) {
        val permissions: TomlTable = doc.ensureTable(PERMISSIONS)
        val written = (permissions[ALLOW.substringAfter('.')] as? TomlValue.Raw)?.text
        permissions[ALLOW.substringAfter('.')] = TomlValue.Raw(appended(written, TomlValue.quote(rule)))
    }
    replace(target, doc.toString())
    return true
}

// One rule per line, like the list a person writes by hand; an array the user kept on one line stays on one.
private fun appended(
    array: String?,
    item: String,
): String {
    val text = array?.trim().orEmpty()
    val close = text.lastIndexOf(']')
    val head = if (close > 0) text.substring(0, close).trimEnd() else "["
    return when {
        head == "[" -> "[\n    $item,\n]"
        '\n' in text -> "${withComma(head)}\n    $item,\n]"
        else -> "${head.removeSuffix(",")}, $item]"
    }
}

// The comma goes after the last item's code: a comment after the item keeps its place behind it.
private fun withComma(head: String): String {
    val start = head.lastIndexOf('\n') + 1
    val line = head.substring(start)
    val hash = commentStart(line)
    val code = (if (hash < 0) line else line.substring(0, hash)).trimEnd()
    // A line that is only a comment, or an item that has its comma, needs none.
    if (code.isEmpty() || code.endsWith(',') || code.endsWith('[')) return head
    val comment = if (hash < 0) "" else " ${line.substring(hash)}"
    return "${head.substring(0, start)}$code,$comment"
}

private fun commentStart(line: String): Int {
    var quote: Char? = null
    var escaped = false
    line.forEachIndexed { at, c ->
        when {
            escaped -> escaped = false
            quote == '"' && c == '\\' -> escaped = true
            quote != null && c == quote -> quote = null
            quote == null && (c == '"' || c == '\'') -> quote = c
            quote == null && c == '#' -> return at
        }
    }
    return -1
}
