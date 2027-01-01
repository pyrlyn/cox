package cox.cli

import cox.protocol.CoxJson
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.readString
import kotlinx.io.writeString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** What a case checks: [stdout] and [stderr] when given (absent is unchecked), and the exit [code]. */
internal class Expected(
    val stdout: String?,
    val stderr: String?,
    val code: Int,
)

/**
 * One trycmd case, the archive's or cox's own, read the way trycmd reads it: [args] run as `cox`, [expected] checked, [env]
 * added to the run, and with [sandbox] the run happens in a copy of `<case>.in` that must end up equal to
 * `<case>.out`.
 */
internal class TrycmdCase(
    val name: String,
    val args: List<String>,
    val expected: Expected,
    val env: Map<String, String>,
    val sandbox: Boolean,
) {
    /** Holds what the run printed on [console] and its [exit] code to what the case expects. */
    fun check(
        exit: Int,
        console: RecordingConsole,
    ) {
        val stdout = console.out.joinToString("") { "$it\n" }
        val stderr = console.err.joinToString("") { "$it\n" }
        assertEquals(expected.code, exit, "exit code of $name; stderr:\n$stderr")
        expected.stdout?.let { assertTrue(trycmdMatches(it, stdout), "stdout of $name:\n$stdout\nwanted:\n$it") }
        expected.stderr?.let { assertTrue(trycmdMatches(it, stderr), "stderr of $name:\n$stderr\nwanted:\n$it") }
    }

    companion object {
        /** The case [name] whose TOML reads as [doc]. */
        fun of(
            name: String,
            doc: JsonObject,
        ): TrycmdCase =
            TrycmdCase(
                name = name,
                args = (doc["args"] as JsonArray).map { (it as JsonPrimitive).content },
                expected =
                    Expected(
                        stdout = doc.text("stdout"),
                        stderr = doc.text("stderr"),
                        code = ((doc["status"] as? JsonObject)?.get("code") as? JsonPrimitive)?.intOrNull ?: 0,
                    ),
                env =
                    ((doc["env"] as? JsonObject)?.get("add") as? JsonObject)
                        ?.mapValues { (it.value as JsonPrimitive).content }
                        .orEmpty(),
                sandbox = ((doc["fs"] as? JsonObject)?.get("sandbox") as? JsonPrimitive)?.content == "true",
            )

        private fun JsonObject.text(key: String): String? = (get(key) as? JsonPrimitive)?.content
    }
}

/** cox's own cases of `cox run` (`fixtures/run`), read from their JSON twins, since the JVM has no TOML reader. */
internal fun ownRunCases(): List<TrycmdCase> =
    RunFixtures.files
        .filterKeys { it.startsWith("run_") && it.endsWith(JSON) }
        .map { (name, text) -> TrycmdCase.of(name.removeSuffix(JSON), CoxJson.parseToJsonElement(text) as JsonObject) }

private const val JSON = ".json"

private const val ANY_LINES = "..."
private const val ANY_TEXT = "[..]"

/**
 * Whether [actual] is what [expected] allows, as trycmd matches: a line `...` stands for any number of lines, and
 * `[..]` inside a line for any text on that line.
 */
internal fun trycmdMatches(
    expected: String,
    actual: String,
): Boolean {
    val want =
        expected
            .removeSuffix("\n")
            .takeIf { it.isNotEmpty() }
            ?.split('\n')
            .orEmpty()
    val got =
        actual
            .removeSuffix("\n")
            .takeIf { it.isNotEmpty() }
            ?.split('\n')
            .orEmpty()
    val known = HashMap<Pair<Int, Int>, Boolean>()

    fun from(
        i: Int,
        j: Int,
    ): Boolean =
        known.getOrPut(i to j) {
            when {
                i == want.size -> j == got.size
                want[i] == ANY_LINES -> (j..got.size).any { from(i + 1, it) }
                else -> j < got.size && lineMatches(want[i], got[j]) && from(i + 1, j + 1)
            }
        }
    return from(0, 0)
}

private fun lineMatches(
    pattern: String,
    line: String,
): Boolean = Regex(pattern.split(ANY_TEXT).joinToString(".*?") { Regex.escape(it) }).matches(line)

/** Every file under [root], keyed by its path relative to it. */
internal fun filesUnder(root: Path): Map<String, String> {
    val files = mutableMapOf<String, String>()

    fun walk(
        dir: Path,
        prefix: String,
    ) {
        for (entry in SystemFileSystem.list(dir)) {
            val key = prefix + entry.name
            if (SystemFileSystem.metadataOrNull(entry)?.isDirectory == true) {
                walk(entry, "$key/")
            } else {
                files[key] = SystemFileSystem.source(entry).buffered().use { it.readString() }
            }
        }
    }
    walk(root, "")
    return files
}

/** Writes [files], keyed by relative path, under [root]. */
internal fun writeTree(
    root: Path,
    files: Map<String, String>,
) {
    for ((key, text) in files) {
        val path = Path(root, key)
        path.parent?.let { SystemFileSystem.createDirectories(it) }
        SystemFileSystem.sink(path).buffered().use { it.writeString(text) }
    }
}
