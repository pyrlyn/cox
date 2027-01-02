package cox.tools

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** How git's answers become an order. The answers below are in the form git 2.43 gives them. */
class RecentChangesTest {
    private val asked = ArrayList<List<String>>()

    private suspend fun under(
        prefix: String?,
        status: String? = "",
        log: String? = "",
        settings: String? = "core.bare\u0000",
    ): List<String> =
        RecentChanges { _, args ->
            asked += args
            when {
                "rev-parse" in args -> prefix
                "config" in args -> settings
                "status" in args -> status
                else -> log
            }
        }.under("/work")

    private fun records(vararg records: String): String = records.joinToString("") { "$it\u0000" }

    @Test
    fun uncommittedFilesLeadThenTheLastCommitsEachOnce() =
        runTest {
            val status = records(" M m.rs", "?? new file.rs", "D  gone.rs")
            // Two commits; a blank record stands between them.
            val log = "z.rs\u0000\u0000d/\u00E9.rs\u0000m.rs\u0000z.rs\u0000"
            val expected = listOf("m.rs", "new file.rs", "gone.rs", "z.rs", "d/\u00E9.rs")
            assertEquals(expected, under("\n", status, log))
        }

    @Test
    fun theOldNameOfARenameIsNotAChange() =
        runTest {
            val status = records("R  now.rs", "README.md", "C  copy.rs", "CHANGES", " M after.rs")
            assertEquals(listOf("now.rs", "copy.rs", "after.rs"), under("\n", status))
        }

    @Test
    fun pathsAreRelativeToTheDirectoryAndOthersAreLeftOut() =
        runTest {
            val status = records(" M sub/a.rs", " M other/b.rs", "?? subway.rs")
            assertEquals(listOf("a.rs", "c/d.rs"), under("sub/\n", status, "sub/c/d.rs\u0000top.rs\u0000"))
        }

    @Test
    fun outsideARepositoryNothingIsRecentAndAFailedReadIsNoReason() =
        runTest {
            assertEquals(emptyList(), under(prefix = null))
            assertEquals(1, asked.size)
            assertEquals(listOf("a.rs"), under("\n", status = null, log = "a.rs\u0000"))
            assertEquals(listOf("a.rs"), under("\n", status = records(" M a.rs"), log = null))
        }

    @Test
    fun everyReadLeavesTheRepositoryAloneAndStartsNoProgramOfItsSettings() =
        runTest {
            under("\n")
            val quiet = asked.first().takeWhile { it != "rev-parse" }
            assertEquals(listOf("--no-optional-locks", "-c", "core.fsmonitor=false"), quiet.take(3))
            listOf("", "ext.", "file.", "git.", "http.", "https.", "ssh.").forEach {
                assertTrue("protocol.${it}allow=never" in quiet, "$quiet")
            }
            assertEquals(listOf("rev-parse", "config", "status", "log"), asked.map { it[quiet.size] })
            assertTrue(asked.all { it.take(quiet.size) == quiet }, "$asked")
            assertTrue("--no-show-signature" in asked.last(), "$asked")
        }

    @Test
    fun theFiltersOfTheSettingsAreSwitchedOffForTheStatus() =
        runTest {
            val settings = records("filter.lfs.clean", "filter.lfs.process", "filter.lfs.required", "filter.lfs.smudge")
            assertEquals(listOf("a.rs"), under("\n", records(" M a.rs"), settings = settings))
            val status = asked.single { "status" in it }.takeWhile { it != "status" }.takeLast(6)
            val off = listOf("-c", "filter.lfs.clean=", "-c", "filter.lfs.process=", "-c", "filter.lfs.required=false")
            assertEquals(off, status)
        }

    @Test
    fun withoutAWayToSwitchThemOffTheCommitsRankAlone() =
        runTest {
            val long = records("filter.a.clean", "x".repeat(256 * 1024))
            for (settings in listOf(null, records("filter.a=b.clean"), records("filter.a\nb.process"), long)) {
                assertEquals(listOf("b.rs"), under("\n", records(" M a.rs"), "b.rs\u0000", settings))
            }
            assertTrue(asked.none { "status" in it }, "$asked")
        }
}
