package cox.store

import cox.store.db.CoxDatabase
import kotlin.test.Test
import kotlin.test.assertEquals

class PlatformSqliteTest {
    @Test
    fun schemaQueriesAndFts5RunOnThePlatformSqlite() {
        val driver = openDriver(":memory:")
        try {
            CoxDatabase.Schema.create(driver)
            val db = CoxDatabase(driver)
            db.sessionsQueries.insert("s1", "t", "t", "/w", "w", null, null, "/r.jsonl", null)
            assertEquals(
                "/w",
                db.sessionsQueries
                    .byId("s1")
                    .executeAsOne()
                    .cwd,
            )
            db.searchQueries.indexRollout("s1", "1", "the quick brown fox")
            assertEquals(
                listOf("s1"),
                db.searchQueries
                    .searchRollout("brown", 5)
                    .executeAsList()
                    .map { it.session_id },
            )
        } finally {
            driver.close()
        }
    }
}
