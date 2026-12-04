package cox.tools

import cox.protocol.Workspace
import cox.sandbox.testkit.FakeConfinedFiles
import cox.sandbox.testkit.FakeTree
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

private const val PATCH = ".patch"
private const val WORK = "/work"
private const val CORPUS_SIZE = 25

/**
 * The archive's golden corpus through the tool: each patch is applied to a copy of its `before` tree and the result
 * must be its `after` tree, file for file. The engine has the same test over maps; here the paths are confined and
 * the files written.
 */
class ApplyPatchGoldenTest {
    @Test
    fun v4aGoldenCorpusAppliesEveryPatch() =
        runTest {
            val cases = V4aFixtures.files.keys.filter { it.endsWith(PATCH) }
            assertEquals(CORPUS_SIZE, cases.size, "the corpus is $CORPUS_SIZE golden patches")

            for (case in cases) {
                val name = case.removeSuffix(PATCH)
                val tree = FakeTree().dir(WORK)
                for ((path, content) in golden("$name.before/")) tree.file("$WORK/$path", content)
                val files = FakeConfinedFiles(tree)

                val out =
                    ApplyPatchTool(files).output(
                        buildJsonObject { put("patch", V4aFixtures.files.getValue(case)) },
                        testCx(workspace = Workspace(cwd = WORK, roots = listOf(WORK))),
                    )

                assertFalse(out.isError, "$name: the tool reported an error")
                assertEquals(
                    golden("$name.after/"),
                    snapshot(tree, WORK),
                    "$name: the applied tree is not the golden one",
                )
            }
        }

    private fun golden(prefix: String): Map<String, String> =
        V4aFixtures.files.filterKeys { it.startsWith(prefix) }.mapKeys { it.key.removePrefix(prefix) }

    /** Every file under [dir], keyed by its path below [WORK]. */
    private fun snapshot(
        tree: FakeTree,
        dir: String,
    ): Map<String, String> =
        tree.list(dir).fold(emptyMap()) { found, name ->
            val path = "$dir/$name"
            val text = tree.text(path)
            found + if (text == null) snapshot(tree, path) else mapOf(path.removePrefix("$WORK/") to text)
        }
}
