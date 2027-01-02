package cox.session

import cox.memory.memoryHome
import cox.protocol.ContextConfig
import cox.protocol.Tool
import cox.provider.testkit.FakeTransport
import cox.sandbox.testkit.FakeCommandRunner
import cox.sandbox.testkit.FakeConfinedFiles
import cox.sandbox.testkit.FakeHost
import cox.sandbox.testkit.FakeRun
import cox.sandbox.testkit.FakeTree
import cox.store.SqliteStore
import cox.store.testkit.withHome
import cox.tools.BashHost
import cox.tools.shell.ShellHost
import kotlinx.coroutines.coroutineScope
import kotlinx.io.files.Path
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private const val TENTHS = 10
private const val PER_MILLE = 1000.0
private const val PERCENT = 100
private const val REPO_MAP = "repo map"
private const val MAP_TOKENS = 1000

/** The cost of a replay without one mechanism and with it, all others being on. */
private class BenchRow(
    val name: String,
    val before: BenchCost,
    val after: BenchCost,
) {
    /** At least one percent; less can come from the way the bench turns a mechanism off. */
    val saves: Boolean get() = (before.input - after.input) * PERCENT >= before.input

    fun line(): String =
        "| $name | ${before.input} | ${after.input} | ${saved(before.input, after.input)} | " +
            "${saved(before.priced, after.priced)} |"

    private fun saved(
        before: Long,
        after: Long,
    ): String {
        val tenths = ((before - after) * PER_MILLE / before).roundToInt()
        return "${if (tenths < 0) "-" else ""}${abs(tenths) / TENTHS}.${abs(tenths) % TENTHS} %"
    }
}

/**
 * What each mechanism of K8 saves over the same written sessions. `mise run bench:context` prints the tables of
 * docs/design/k8-context.md.
 */
class ContextBenchTest {
    private val defaults = ContextConfig()

    /** The run that leaves one mechanism out. */
    private val without =
        mapOf(
            "cut of long results" to BenchVariant(defaults.copy(toolOutputVisibleBytes = Int.MAX_VALUE)),
            "folded JSON" to BenchVariant(foldsJson = false),
            "repeated reads" to BenchVariant(defaults.copy(dedupWindowTurns = 0)),
            "outlines" to BenchVariant(outlines = false),
            "deferred tools" to BenchVariant(deferred = false),
            "old results" to BenchVariant(defaults.copy(microcompactAfterTurns = Int.MAX_VALUE)),
        )

    private suspend fun rows(replay: suspend (BenchVariant) -> BenchCost): List<BenchRow> {
        val shipped = replay(BenchVariant())
        // The one that is off as shipped, so here the run with it is the extra one.
        val mapped = replay(BenchVariant(defaults.copy(repomapBudgetTokens = MAP_TOKENS)))
        return without.map { (name, variant) -> BenchRow(name, replay(variant), shipped) } +
            BenchRow(REPO_MAP, shipped, mapped)
    }

    private fun print(
        title: String,
        rows: List<BenchRow>,
    ) {
        println("$title, ${rows.first().after.calls} calls")
        println("| Mechanism | Input without it | Input with it | Saved | Saved at cache prices |")
        println("|---|---|---|---|---|")
        rows.forEach { println(it.line()) }
    }

    private fun bench(test: suspend (ContextBench) -> Unit) =
        withHome { home ->
            val store = SqliteStore.open(home)
            try {
                test(ContextBench(tools(home, store), repoMapper(machine(ContextBench.repository()))))
            } finally {
                store.close()
            }
        }

    private fun machine(tree: FakeTree): Machine {
        val shell = ShellParts(FakeCommandRunner { FakeRun() }, tree, BashHost(ShellHost.UNIX, NoShells, emptyMap()))
        return Machine(FakeTransport(), parser = null, FakeHost.MAC, FakeConfinedFiles(tree), shell)
    }

    private suspend fun tools(
        home: Path,
        store: SqliteStore,
    ): List<Tool> {
        val machine = machine(ContextBench.workspace())
        return coroutineScope { builtinTools(machine, ToolSources(null, store, memoryHome(home, "/work"), this)) }
    }

    @Test
    fun shortSessionsSaveByWhatIsNeverSent() =
        bench { bench ->
            val rows = rows { bench.replayEach(BenchSession.all(), it) }
            print("Six sessions of six turns", rows)

            // The results of six turns are never old, so nothing is cleared. The script reads no less for a map.
            assertEquals(listOf("outlines", "old results", REPO_MAP), rows.filterNot { it.saves }.map { it.name })
            val map = rows.last()
            val perCall = (map.after.input - map.before.input) / map.after.calls
            assertTrue(perCall in MAP_TOKENS * 9 / 10..MAP_TOKENS * 11 / 10, "$perCall tokens a call")
        }

    @Test
    fun aLongSessionSavesByEveryMechanism() =
        bench { bench ->
            val session = BenchSession.all().reduce(BenchSession::plus)
            val rows = rows { bench.replay(session, it) }
            // The smallest window that holds the whole session, so that compaction is a choice and not a rescue.
            val shipped = rows.first().after
            val compacted = bench.replay(session, BenchVariant(window = shipped.largest))
            val all = rows + BenchRow("compaction", shipped, compacted)
            print("One session of 36 turns", all)

            // The sessions also read an outlined file whole, and a pointer to that text is shorter than an outline.
            assertEquals(listOf("outlines", REPO_MAP), all.filterNot { it.saves }.map { it.name })
            assertEquals(shipped, bench.replay(session), "a replay is the same every time")
        }
}
