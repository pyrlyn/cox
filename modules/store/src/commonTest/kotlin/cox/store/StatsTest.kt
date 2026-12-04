package cox.store

import cox.protocol.Job
import cox.protocol.ModelId
import cox.protocol.ProviderId
import cox.protocol.SessionId
import cox.protocol.SessionRow
import cox.protocol.Tier
import cox.protocol.Usage
import cox.protocol.UsageRow
import kotlinx.io.files.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class StatsTest {
    private suspend fun SqliteStore.create(
        parent: SessionId? = null,
        cwd: String = "/tmp/work",
    ): SessionId {
        val id = SessionId.new()
        sessionCreate(SessionRow(id, "", cwd, projectSlug = "work", parentId = parent, rolloutPath = ""))
        return id
    }

    private suspend fun SqliteStore.spend(
        session: SessionId,
        context: Int,
        cost: Double,
        turn: Int = 1,
    ) = usageInsert(
        UsageRow(
            session,
            turn,
            Job.Main,
            Tier.CODE,
            ProviderId.Anthropic,
            ModelId("claude-sonnet-5"),
            effort = null,
            usage = Usage(context, 0, 0, 0, estimated = false, costUsd = cost, latencyMs = 1),
        ),
    )

    /** Ported from `sessions_tree_nests_children` (T26.3). */
    @Test
    fun theTreeNestsChildrenUnderTheirParents() =
        withHome { home ->
            withStore(home) { store ->
                val root = store.create()
                val fork = store.create(root)
                val grandchild = store.create(fork)
                val other = store.create()
                val sibling = store.create(root)

                val shape = store.sessionsTree(TREE_LIMIT).map { it.info.id to it.depth }
                val expected = listOf(other to 0, root to 0, sibling to 1, fork to 1, grandchild to 2)
                assertEquals(expected.map { (id, depth) -> id.value to depth }, shape)

                val page = store.sessionsTree(2)
                assertTrue(page.all { it.depth == 0 }, "a parent outside the page makes its child a root: $page")
            }
        }

    /** Ported from `children_lists_direct_children_oldest_first` (T37.29.6). */
    @Test
    fun childrenAreTheDirectOnesOldestFirst() =
        withHome { home ->
            withStore(home) { store ->
                val root = store.create()
                val first = store.create(root)
                store.create(first)
                store.create()
                val second = store.create(root)
                assertEquals(listOf(first, second), store.children(root))
            }
        }

    /** Ported from `project_totals_match_sum_of_sessions` (T28.2). */
    @Test
    fun projectTotalsAreTheSumOfItsSessions() =
        withHome { home ->
            withStore(home) { store ->
                val (first, second) = List(2) { store.create() }
                store.spend(first, 100, 0.01)
                store.spend(first, 200, 0.02, turn = 2)
                store.spend(second, 50, 0.005)

                val totals = store.projectTotals("work")
                assertEquals(ProjectTotals(sessions = 2, turns = 3, costUsd = totals.costUsd, tokens = 350), totals)
                assertEquals(0.035, totals.costUsd, COST_TOLERANCE)
                assertEquals(ProjectTotals(0, 0, 0.0, 0), store.projectTotals("no-such-project"))
                assertEquals(listOf("work"), store.projectSlugs())
            }
        }

    /** Ported from `project_spend_sums_the_sessions_under_the_folder_since_the_cutoff`. */
    @Test
    fun projectSpendSumsTheFoldersUnderTheRootSinceTheCutoff() =
        withHome { home ->
            withStore(home) { store ->
                for ((cwd, cost) in listOf("/work/cox" to 1.25, "/work/cox/crates/app" to 0.5)) {
                    store.spend(store.create(cwd = cwd), 10, cost)
                }
                store.spend(store.create(cwd = "/work/cox-other"), 10, 7.0)
                store.spend(store.create(cwd = "/elsewhere"), 10, 9.0)

                val root = Path("/work/cox")
                assertEquals(1.75, store.projectSpend(root, "2000-01-01T00:00:00.000Z"), "a sibling is not the project")
                assertEquals(0.0, store.projectSpend(root, "2999-01-01T00:00:00.000Z"), "rows before the cutoff")
            }
        }

    @Test
    fun usageGroupsByPeriodTierAndJob() =
        withHome { home ->
            withStore(home) { store ->
                val id = store.create()
                store.spend(id, 100, 0.25)
                store.spend(id, 50, 0.5, turn = 2)
                val all = store.usageByPeriod(Period.ALL).single()
                assertEquals(TierJobRow("all", "code", "main", 2, 150, 0, 0, 0, 150, 0.75), all)
                assertEquals(listOf("2027-01-15"), store.usageByPeriod(Period.DAY).map { it.period })
                assertEquals(listOf("2027-01"), store.usageByPeriod(Period.MONTH).map { it.period })
                assertEquals(Activity(0.75, 1), store.activitySince("2000-01-01T00:00:00.000Z"))
            }
        }

    private companion object {
        const val TREE_LIMIT = 10
        const val COST_TOLERANCE = 1e-12
    }
}
