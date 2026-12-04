package cox.store

import cox.store.testkit.withHome
import cox.store.testkit.withStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MemoryTest {
    private suspend fun SqliteStore.seed(
        name: String,
        body: String,
        files: List<String>,
    ) {
        memoryUpsert(MemoryEntry(PROJECT, name, "$name.md", "fact", body))
        memorySetFiles(PROJECT, name, files)
    }

    private fun List<MemoryHit>.names() = map { it.name }

    /** Ported from `memory_upsert_and_search_roundtrip`: a re-save replaces the text, leaving no ghost rows. */
    @Test
    fun aSavedEntryIsFoundAndAReSaveReplacesItsText() =
        withHome { home ->
            withStore(home) { store ->
                store.memoryUpsert(
                    MemoryEntry(
                        PROJECT,
                        "auth-flow",
                        "auth-flow.md",
                        "decision",
                        "Login goes through auth.rs with sessions.",
                    ),
                )
                val hit = store.memorySearch("sessions auth", LIMIT).single()
                assertEquals("auth-flow" to "auth-flow.md", hit.name to hit.path)

                store.memoryUpsert(
                    MemoryEntry(PROJECT, "auth-flow", "auth-flow.md", "fact", "Completely different words here."),
                )
                assertTrue(store.memorySearch("sessions", LIMIT).isEmpty())
                assertEquals(listOf("auth-flow"), store.memorySearch("different words", LIMIT).names())
            }
        }

    /** Ported from `memory_search_ranks_a_fact_linked_to_a_touched_file_first` (T59.10). */
    @Test
    fun anEntryLinkedToATouchedFileRanksFirst() =
        withHome { home ->
            withStore(home) { store ->
                store.seed("alpha", "cache invalidation rule", listOf("/w/a.rs"))
                store.seed("beta", "cache invalidation rule", listOf("/w/b.rs"))
                assertEquals(listOf("alpha", "beta"), store.memorySearch("cache invalidation", LIMIT).names())
                val boosted = store.memorySearchTouching("cache invalidation", LIMIT, listOf("/w/b.rs"))
                assertEquals(listOf("beta", "alpha"), boosted.names())
            }
        }

    /** Ported from `memory_search_touching_without_a_matching_touched_path_keeps_text_order`. */
    @Test
    fun touchedFilesThatNoEntryNamesKeepTheTextOrder() =
        withHome { home ->
            withStore(home) { store ->
                store.seed("alpha", "cache invalidation rule", listOf("/w/a.rs"))
                store.seed("beta", "cache invalidation rule", listOf("/w/b.rs"))
                for (touched in listOf(emptyList(), listOf("/w/other.rs"))) {
                    val hits = store.memorySearchTouching("cache invalidation", LIMIT, touched)
                    assertEquals(listOf("alpha", "beta"), hits.names(), "$touched")
                }
            }
        }

    /** Ported from `memory_link_never_makes_a_non_matching_fact_a_hit`. */
    @Test
    fun aLinkNeverMakesANonMatchingEntryAHit() =
        withHome { home ->
            withStore(home) { store ->
                store.seed("alpha", "cache invalidation rule", listOf("/w/a.rs"))
                store.seed("beta", "unrelated gotcha", listOf("/w/b.rs"))
                val hits = store.memorySearchTouching("cache invalidation", LIMIT, listOf("/w/b.rs"))
                assertEquals(listOf("alpha"), hits.names())
            }
        }

    /** Ported from `memory_set_files_replaces_the_earlier_links`. */
    @Test
    fun settingFilesReplacesTheEarlierLinks() =
        withHome { home ->
            withStore(home) { store ->
                store.seed("alpha", "cache invalidation rule", listOf("/w/a.rs"))
                store.seed("beta", "cache invalidation rule", listOf("/w/b.rs", "/w/b.rs"))
                store.memorySetFiles(PROJECT, "beta", listOf("/w/c.rs"))
                val hits = store.memorySearchTouching("cache invalidation", LIMIT, listOf("/w/b.rs"))
                assertEquals(listOf("alpha", "beta"), hits.names(), "the old link is gone")
            }
        }

    private fun row(id: Long) = MemoryRow(id, MemoryHit("m$id", "", ""))

    private fun List<MemoryRow>.ids() = map { it.id }

    /** Ported from `fuse_without_links_keeps_text_order`. */
    @Test
    fun fusionWithoutLinksKeepsTheTextOrder() {
        assertEquals(listOf(3L, 1L, 2L), MemoryRank.fuse(listOf(row(3), row(1), row(2)), emptySet(), LIMIT).ids())
    }

    /** Ported from `fuse_lifts_a_linked_row_above_a_better_text_match`. */
    @Test
    fun fusionLiftsALinkedRowAboveABetterTextMatch() {
        assertEquals(listOf(3L, 1L, 2L), MemoryRank.fuse(listOf(row(1), row(2), row(3)), setOf(3L), LIMIT).ids())
    }

    /** Ported from `fuse_cuts_to_limit_after_the_lift`. */
    @Test
    fun fusionCutsToTheLimitAfterTheLift() {
        assertEquals(listOf(3L), MemoryRank.fuse(listOf(row(1), row(2), row(3)), setOf(3L), 1).ids())
    }

    private companion object {
        const val PROJECT = "proj"
        const val LIMIT = 5
    }
}
