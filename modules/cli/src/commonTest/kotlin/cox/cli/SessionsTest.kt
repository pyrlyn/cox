package cox.cli

import cox.protocol.Effort
import cox.protocol.Job
import cox.protocol.ModelId
import cox.protocol.ProviderId
import cox.protocol.SessionId
import cox.protocol.Tier
import cox.protocol.Usage
import cox.protocol.UsageRow
import cox.store.SessionInfo
import cox.store.TreeRow
import cox.store.testkit.withHome
import cox.tui.treePrefix
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.writeString
import kotlinx.serialization.json.JsonElement
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The pure shaping behind `cox sessions`; the command line itself is in `SessionsCommandTest`. */
class SessionsTest {
    private fun info(
        id: String,
        updatedAt: String,
        cwd: String = "/tmp/work",
    ) = SessionInfo(id, null, cwd, updatedAt, updatedAt, TURNS, COST, null)

    // 2026-09-03T12:00:00Z.
    private val now = 20_699L * DAY + 12 * HOUR

    /** A script reads the archive's numbers, which serde_json wrote as `0.0001`, never as `1.0E-4`. */
    @Test
    fun costsInTheJsonAreWrittenAsTheArchiveWroteThem() {
        val row = Row("abc", "", "/tmp/work", "now", TURNS, SMALL_COST, 0, worktree = false)
        val text = PrettyJson.encodeToString(JsonElement.serializer(), listJson(listOf(row), emptyList()))
        assertTrue("\"cost_usd\": 0.0001" in text, text)
    }

    /** Ported from `sessions_age_buckets`. */
    @Test
    fun ageBuckets() {
        assertEquals("now", ageOf("2026-09-03T11:59:00Z", now))
        assertEquals("30m", ageOf("2026-09-03T11:30:00Z", now))
        assertEquals("5h", ageOf("2026-09-03T07:00:00Z", now))
        assertEquals("9d", ageOf("2026-08-25T12:00:00Z", now))
        assertEquals("2026-06-01", ageOf("2026-06-01T00:00:00Z", now))
        assertEquals("?", ageOf("garbage", now))
    }

    @Test
    fun aTimeInTheFutureIsNowAndAnOldOneNeverCrashes() {
        assertEquals("now", ageOf("2026-09-04T12:00:00Z", now))
        assertNull(unixOfRfc3339("1969-12-31T23:59:59Z"))
        assertEquals(0L, unixOfRfc3339("1970-01-01T00:00:00.123+02:00"))
        assertNull(unixOfRfc3339("2026-13-45T99:99:99Z"))
    }

    /** Ported from `sessions_detail_groups_by_provider_model_effort`. */
    @Test
    fun detailGroupsByProviderModelAndEffort() {
        val session = info("abc", "2026-09-03T11:00:00Z").copy(createdAt = "2026-09-03T10:30:00Z")

        fun usage(
            effort: Effort?,
            input: Int,
        ) = UsageRow(
            SessionId.new(),
            1,
            Job.Main,
            Tier.CODE,
            ProviderId.Anthropic,
            ModelId("claude-sonnet-5"),
            effort,
            Usage(input, 5, 0, 0, estimated = false, costUsd = 0.01, latencyMs = 1),
        )
        val detail = detailOf(session, listOf(usage(Effort.HIGH, 100), usage(Effort.HIGH, 200), usage(null, 7)))
        assertEquals(1800L, detail.durationSecs)
        // Two effort values, so two groups: the untracked row keeps its own.
        assertEquals(2, detail.byModel.size)
        val high = detail.byModel.single { it.effort == "high" }
        assertEquals(2L to 300L, high.calls to high.inputTokens)
        assertEquals("anthropic", high.provider)
        assertEquals(1L, detail.byModel.single { it.effort == "-" }.calls)
    }

    @Test
    fun aSessionWithoutATimeHasNoDuration() {
        assertNull(detailOf(info("abc", "later"), emptyList()).durationSecs)
        assertEquals("untitled", detailOf(info("abc", "later"), emptyList()).title)
    }

    /** Ported from `sessions_list_rows_shape`. */
    @Test
    fun listRowsShape() {
        val rows = listRows(listOf(TreeRow(info("abc", "2026-09-03T11:00:00Z"), 1)), now)
        assertEquals(1, rows.size)
        assertEquals(1, rows[0].depth)
        assertEquals("untitled", rows[0].title)
        assertEquals("1h", rows[0].age)
        assertEquals(TURNS, rows[0].turns)
    }

    /** Ported from `sessions_marks_worktree_sessions`. */
    @Test
    fun worktreeSessionsAreMarked() =
        withHome { root ->
            val dirs = listOf("linked", "main", "sub", "gone").map { Path(root, it) }
            val (linked, main, submodule) = dirs
            SystemFileSystem.createDirectories(Path(main, ".git"))
            SystemFileSystem.createDirectories(submodule)
            write(Path(linked, ".git"), "gitdir: /r/repo/.git/worktrees/repo-t9\n")
            write(Path(submodule, ".git"), "gitdir: ../.git/modules/sub\n")
            val rows =
                listRows(
                    dirs.map { TreeRow(info("abc", "2026-09-03T11:00:00Z", "$it"), 0) },
                    0,
                )
            assertEquals(listOf(true, false, false, false), rows.map { it.worktree })
            assertTrue(cwdCell(rows[0]).startsWith("⧉ "), cwdCell(rows[0]))
            assertFalse('⧉' in cwdCell(rows[1]))
        }

    @Test
    fun aWindowsPathToAWorktreeCounts() =
        withHome { root ->
            write(Path(root, ".git"), "gitdir: C:\\r\\repo\\.git\\worktrees\\t9")
            assertTrue(isLinkedWorktree(root))
        }

    @Test
    fun treePrefixAndTruncation() {
        assertEquals("", treePrefix(0))
        assertEquals("└ ", treePrefix(1))
        assertEquals("  └ ", treePrefix(2))
        assertEquals("short", truncate("short", 24))
        assertEquals("abcd…", truncate("abcdefgh", 5))
        // Measured in bytes, as the archive did: "é" is two, so four of them overflow a width of seven.
        assertEquals("éééé…", truncate("éééé", 7))
        assertEquals("éééé", truncate("éééé", 8))
        assertEquals("1h02m03s", duration(HOUR + 2 * MINUTE + 3))
    }

    @Test
    fun theLimitIsAtLeastOneAndNeverOverflows() {
        assertEquals(DEFAULT_LIMIT, sessionsLimit(null))
        assertEquals(1, sessionsLimit("0"))
        assertEquals(7, sessionsLimit("7"))
        assertEquals(Int.MAX_VALUE / GREP_HITS_PER_SESSION, sessionsLimit("99999999999999999999"))
    }

    private fun write(
        path: Path,
        text: String,
    ) {
        path.parent?.let { SystemFileSystem.createDirectories(it) }
        SystemFileSystem.sink(path).buffered().use { it.writeString(text) }
    }

    private companion object {
        const val TURNS = 3L
        const val COST = 0.02
        const val SMALL_COST = 0.0001
        const val MINUTE = 60L
        const val HOUR = 3600L
        const val DAY = 86_400L
    }
}
