package cox.memory

import cox.protocol.Archive
import cox.protocol.ArchiveId
import cox.protocol.ArchivePut
import cox.protocol.CallId
import cox.protocol.Event
import cox.protocol.Risk
import cox.protocol.SessionId
import cox.protocol.ToolCall
import cox.protocol.ToolCx
import cox.protocol.ToolError
import cox.protocol.ToolException
import cox.protocol.Workspace
import cox.sandbox.testkit.FakeConfinedFiles
import cox.sandbox.testkit.FakeTree
import cox.store.MemoryEntry
import cox.store.SqliteStore
import cox.store.memorySearchTouching
import cox.store.memoryUpsert
import cox.store.testkit.sessionRow
import cox.store.testkit.withHome
import cox.store.testkit.withStore
import kotlinx.io.files.Path
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

private const val WS = "/ws"

private object NoArchive : Archive {
    override suspend fun put(put: ArchivePut): ArchiveId = ArchiveId.new()

    override suspend fun get(id: ArchiveId): ByteArray = ByteArray(0)
}

private fun cx(session: SessionId = SessionId.new()) =
    ToolCx(session, CallId.new(), Workspace(cwd = WS, roots = listOf(WS)), NoArchive, output = {})

private fun input(vararg fields: Pair<String, String>): JsonElement =
    JsonObject(fields.associate { (key, value) -> key to JsonPrimitive(value) })

private fun requested(
    name: String,
    subject: String,
) = Event.ToolCallRequested(ToolCall(CallId.new(), name, JsonObject(emptyMap()), Risk.READ_ONLY, subject))

/** Ported from the archive's `cox-tools` memory tests; the store is the real one, in a scratch folder. */
class MemoryToolsTest {
    private val tree = FakeTree().dir("$WS/src").file("$WS/src/auth.rs", "")
    private val files = FakeConfinedFiles(tree)

    private fun memory(home: Path) = MemoryHome("proj", Path(home, "proj", "memory"))

    private suspend fun SqliteStore.save(
        home: MemoryHome,
        vararg fields: Pair<String, String>,
    ) = MemorySaveTool(this, home, files).call(input(*fields), cx())

    @Test
    fun aSaveWritesTheFileTheIndexAndTheStoreRow() =
        withHome { root ->
            withStore(root) { store ->
                val home = memory(root)
                val body = "Login goes through auth.rs."
                val out =
                    store.save(
                        home,
                        "name" to "auth-flow",
                        "body" to body,
                        "description" to "Auth entry point.",
                        "type" to "decision",
                    )
                assertEquals("saved memory `auth-flow`", out.text)
                val file = readTextOrNull(Path(home.dir, "auth-flow.md")).orEmpty()
                assertTrue("name: auth-flow" in file, file)
                assertEquals(listOf(Entry("auth-flow", "Auth entry point.")), loadIndex(home.dir))
                assertEquals(listOf("auth-flow"), store.searchNames("login auth"))
            }
        }

    @Test
    fun aSearchFallsBackToTheFilesTheStoreDoesNotKnow() =
        withHome { root ->
            withStore(root) { store ->
                val home = memory(root)
                saveFact(home.dir, "auth-flow", "d", "fact", "Login goes through auth.rs with sessions.")
                saveFact(home.dir, "widget-api", "d", "fact", "Canvas holds widgets by id.")
                val out = MemorySearchTool(store, home, files).call(input("query" to "sessions auth"), cx())
                assertTrue("auth-flow" in out.text, out.text)
                assertFalse("widget-api" in out.text, out.text)
            }
        }

    @Test
    fun aSearchListsTheStoresHitsBeforeTheFiles() =
        withHome { root ->
            withStore(root) { store ->
                val home = memory(root)
                store.memoryUpsert(
                    MemoryEntry("proj", "indexed-fact", "indexed-fact.md", "fact", "the query term appears here"),
                )
                saveFact(home.dir, "file-fact", "d", "fact", "query term in a file")
                val text = MemorySearchTool(store, home, files).call(input("query" to "query term"), cx()).text
                assertTrue(text.indexOf("indexed-fact") in 0 until text.indexOf("file-fact"), text)
                val none = MemorySearchTool(store, home, files).call(input("query" to "absent"), cx())
                assertEquals("no memories match \"absent\"", none.text)
            }
        }

    @Test
    fun aSaveLinksOnlyFilesThatExistUnderTheWorkspace() =
        withHome { root ->
            withStore(root) { store ->
                val body = "See `src/auth.rs:42`, not missing.rs, /etc/passwd or ../outside.rs."
                assertEquals(listOf("$WS/src/auth.rs"), linkedFiles(files, body, cx()))
                // The link lifts the fact when the session touched that file.
                store.save(memory(root), "name" to "auth-flow", "body" to body)
                store.save(memory(root), "name" to "other", "body" to "See missing.rs and nothing else.")
                assertEquals(listOf("auth-flow"), store.searchNames("see", touched = listOf("$WS/src/auth.rs")).take(1))
            }
        }

    @Test
    fun theFilesTheSessionReadOrEditedComeFromItsRollout() =
        withHome { root ->
            withStore(root) { store ->
                val session = SessionId.new()
                store.sessionCreate(sessionRow(session))
                listOf(
                    requested("read", "a.rs"),
                    requested("edit", "b.rs"),
                    requested("bash", "cat c.rs"),
                    requested("read", "a.rs"),
                    requested("read", "/etc/passwd"),
                ).forEach { store.rolloutAppend(session, it) }
                assertEquals(listOf("$WS/a.rs", "$WS/b.rs"), touchedFiles(store, files, cx(session)))
            }
        }

    @Test
    fun badNamesAreRefused() =
        withHome { root ->
            withStore(root) { store ->
                listOf("../x", "UPPER", "has space", "").forEach { bad ->
                    val failure =
                        assertFailsWith<ToolException>(bad) {
                            store.save(
                                memory(root),
                                "name" to bad,
                                "body" to "b",
                            )
                        }
                    assertIs<ToolError.Denied>(failure.error)
                }
                assertFalse(isValidName("dot.name"))
                assertTrue(isValidName("fine-09"))
            }
        }

    @Test
    fun aGetReturnsTheBodyAndRefusesAPathEscape() =
        withHome { root ->
            withStore(root) { store ->
                val home = memory(root)
                val body = "Login goes through auth.rs.\nThe session cookie is set in middleware."
                store.save(home, "name" to "auth-flow", "body" to body, "description" to "Login.", "type" to "decision")
                val get = MemoryGetTool(home)
                val out = get.call(input("name" to "auth-flow"), cx())
                assertEquals(body, out.text)
                assertFalse(out.isError)
                val missing = get.call(input("name" to "absent"), cx())
                assertEquals("no memory `absent`", missing.text)
                assertFalse(missing.isError)
                assertFailsWith<ToolException> { get.call(input("name" to "../x"), cx()) }
            }
        }

    @Test
    fun theIndexIsRebuiltFromTheFolderAndTheSlugIsNeverEmpty() =
        withHome { root ->
            val dir = memory(root).dir
            saveFact(dir, "widget-api", "Canvas holds widgets.", "fact", "More.")
            saveFact(dir, "auth-flow", "Login goes through auth.rs.", "decision", "Details.")
            assertEquals(listOf("auth-flow", "widget-api"), loadIndex(dir).map { it.name })
            assertEquals(2, rebuildIndex(dir))
            assertEquals("default", projectSlug("/"))
            assertEquals("my-app", projectSlug("/nowhere/My App"))
        }
}

private suspend fun SqliteStore.searchNames(
    query: String,
    touched: List<String> = emptyList(),
): List<String> = memorySearchTouching(query, 10, touched).map { it.name }
