package cox.tui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** K6's exit check (k6-tui.md): every archive screen snapshot is drawn, deferred, or, until K6x, not drawn yet. */
class ScreenLedgerTest {
    private val fixtures = TuiFixtures.files.keys

    @Test
    fun everySnapshotIsPlaced() {
        assertEquals(emptyList(), fixtures.filter { ScreenLedger.entry(it) == null }.sorted())
    }

    @Test
    fun theLedgerNamesOnlySnapshotsThatExist() {
        val named = ScreenLedger.drawn.keys + ScreenLedger.deferred.keys + ScreenLedger.notDrawnYet
        assertEquals(emptyList(), (named - fixtures).sorted())
    }

    @Test
    fun aSnapshotIsPlacedOnce() {
        val placements =
            listOf(ScreenLedger.drawn.keys, ScreenLedger.deferred.keys, ScreenLedger.notDrawnYet).flatten()
        assertEquals(placements.size, placements.toSet().size)
    }

    @Test
    fun deferralsMatchTheDesign() {
        val byMilestone =
            ScreenLedger.deferred.values
                .groupingBy { it.milestone }
                .eachCount()
        assertEquals(mapOf("K7" to 17, "K8" to 9, "K10" to 1), byMilestone)
        assertEquals(107, fixtures.size)
    }

    @Test
    fun everyFixtureIsAnInstaSnapshotInOneOfTheTwoForms() {
        val snapshots = fixtures.associateWith { InstaSnapshot.fixture(it) }
        assertTrue(snapshots.values.all { "expression" in it.header || "description" in it.header })
        val debug = snapshots.filterValues { it.isBufferDebug }.keys
        assertEquals(12, debug.size, debug.toString())
        assertTrue(debug.all { TuiFixtures.files.getValue(it).contains("    content: [\n") }, debug.toString())
    }
}
