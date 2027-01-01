package cox.cli

import cox.protocol.ArchiveId
import cox.protocol.StoreError
import cox.protocol.StoreException
import cox.sanitize.sanitize
import cox.sanitize.scrub
import cox.store.SqliteStore
import cox.tools.parseRange
import cox.tools.selectLines
import kotlinx.io.files.Path

/**
 * `cox expand <ID> [--lines START-END]`: the archived output a shortened tool result points to, cleaned for a
 * terminal: whole, or the lines [lines] names, numbered as the `expand` tool numbers them for the model.
 */
internal suspend fun runExpand(
    id: String,
    lines: String?,
    console: Console,
    home: () -> Path,
): Int =
    try {
        val archive = archiveId(id)
        val range = lines?.let { parseRange(it) ?: throw Refused("bad --lines '$it', expected START-END") }
        val text = printable(stored(archive, home()))
        if (range == null) console.write(text) else console.out(selectLines(text, range))
        EXIT_OK
    } catch (e: Refused) {
        fail(e.message.orEmpty(), console)
    } catch (e: StoreException) {
        fail(e.message.orEmpty(), console)
    }

// cox prints an id in upper case; the archive accepted either.
private fun archiveId(text: String): ArchiveId =
    runCatching { ArchiveId(text.uppercase()) }.getOrNull() ?: throw Refused("invalid archive id '$text'")

private suspend fun stored(
    id: ArchiveId,
    home: Path,
): ByteArray {
    val store = SqliteStore.open(home)
    return try {
        store.get(id)
    } catch (e: StoreException) {
        throw if (e.error == StoreError.NotFound) Refused("no archived output ${id.value}", e) else e
    } finally {
        store.close()
    }
}

// A command or a web page wrote this text, so it may not drive the terminal. Lines are picked from the cleaned text:
// a key block is only recognised whole, and its middle lines would pass otherwise.
private fun printable(bytes: ByteArray): String = scrub(sanitize(bytes.decodeToString()))
