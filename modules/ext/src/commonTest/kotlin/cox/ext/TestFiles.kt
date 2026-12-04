package cox.ext

import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.runTest
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.files.SystemTemporaryDirectory
import kotlinx.io.writeString
import kotlin.random.Random

/** A fresh folder under the system temporary folder, removed with everything in it when the test ends. */
internal fun scratch(test: suspend (Path) -> Unit): TestResult =
    runTest {
        val root = Path(SystemTemporaryDirectory, "cox-ext-test-${Random.nextLong().toULong()}")
        SystemFileSystem.createDirectories(root)
        try {
            test(SystemFileSystem.resolve(root))
        } finally {
            deleteTree(root)
        }
    }

internal fun write(
    path: Path,
    text: String,
) {
    path.parent?.let { SystemFileSystem.createDirectories(it) }
    SystemFileSystem.sink(path).buffered().use { it.writeString(text) }
}

/** Every fixture file under [prefix] of [ExtFixtures], written below [root] at its path after the prefix. */
internal fun writeFixtures(
    root: Path,
    prefix: String,
) {
    ExtFixtures.files.filterKeys { it.startsWith("$prefix/") }.forEach { (name, text) ->
        write(Path(root, *name.removePrefix("$prefix/").split('/').toTypedArray()), text)
    }
}

private fun deleteTree(path: Path) {
    val meta = SystemFileSystem.metadataOrNull(path) ?: return
    if (meta.isDirectory) SystemFileSystem.list(path).forEach(::deleteTree)
    SystemFileSystem.delete(path)
}
