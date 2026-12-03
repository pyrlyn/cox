package cox.patch

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The archive's golden corpus: each case is a patch, the tree before it and the tree it must produce. The engine
 * has no filesystem, so a tree is a map from path to content and a staged change is applied to the map.
 */
class GoldenCorpusTest {
    @Test
    fun everyGoldenPatchProducesItsAfterTree() {
        val cases = V4aFixtures.files.keys.filter { it.endsWith(PATCH) }
        assertEquals(25, cases.size, "the corpus is 25 golden patches")

        for (case in cases) {
            val name = case.removeSuffix(PATCH)
            val tree = tree("$name.before/").toMutableMap()

            val changes = V4a.stage(V4a.parse(V4aFixtures.files.getValue(case)), tree.toMap())
            for (change in changes) {
                change.from?.let { tree.remove(it) }
                val after = change.after
                if (after == null) tree.remove(change.path) else tree[change.path] = after
            }

            assertEquals(tree("$name.after/"), tree, "$name: the applied tree is not the golden one")
        }
    }

    private fun tree(prefix: String): Map<String, String> =
        V4aFixtures.files.filterKeys { it.startsWith(prefix) }.mapKeys { it.key.removePrefix(prefix) }

    private companion object {
        const val PATCH = ".patch"
    }
}
