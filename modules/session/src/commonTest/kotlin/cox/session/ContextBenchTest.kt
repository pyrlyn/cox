package cox.session

import cox.memory.memoryHome
import cox.protocol.ContextConfig
import cox.protocol.Tool
import cox.provider.testkit.FakeTransport
import cox.sandbox.testkit.FakeCommandRunner
import cox.sandbox.testkit.FakeConfinedFiles
import cox.sandbox.testkit.FakeHost
import cox.sandbox.testkit.FakeRun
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

private const val TENTHS = 10
private const val PER_MILLE = 1000.0
private const val PERCENT = 100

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
        return without.map { (name, variant) -> BenchRow(name, replay(variant), shipped) }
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
                test(ContextBench(tools(home, store)))
            } finally {
                store.close()
            }
        }

    private suspend fun tools(
        home: Path,
        store: SqliteStore,
    ): List<Tool> {
        val tree = ContextBench.workspace()
        val shell = ShellParts(FakeCommandRunner { FakeRun() }, tree, BashHost(ShellHost.UNIX, NoShells, emptyMap()))
        val machine = Machine(FakeTransport(), parser = null, FakeHost.MAC, FakeConfinedFiles(tree), shell)
        return coroutineScope { builtinTools(machine, ToolSources(null, store, memoryHome(home, "/work"), this)) }
    }

    @Test
    fun shortSessionsSaveByWhatIsNeverSent() =
        bench { bench ->
            val rows = rows { bench.replayEach(BenchSession.all(), it) }
            print("Six sessions of six turns", rows)

            // The results of six turns are never old, so nothing is cleared.
            assertEquals(listOf("outlines", "old results"), rows.filterNot { it.saves }.map { it.name })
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
            assertEquals(listOf("outlines"), all.filterNot { it.saves }.map { it.name })
            assertEquals(shipped, bench.replay(session), "a replay is the same every time")
        }
}
