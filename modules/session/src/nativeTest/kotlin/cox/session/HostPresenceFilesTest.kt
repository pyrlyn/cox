package cox.session

import cox.store.testkit.withHome
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The presence folder on the disk, in a scratch home. */
class HostPresenceFilesTest {
    @Test
    fun aRecordIsWrittenUnderTheHomeReadBackAndRemoved() =
        withHome { home ->
            val files = HostPresenceFiles(home)
            assertEquals(emptyList(), files.names())
            assertNull(files.read("a.json"))
            files.write("a.json", "{}".encodeToByteArray())
            files.write("a.json", "{\"b\":1}".encodeToByteArray())
            assertTrue(SystemFileSystem.exists(Path(home, "presence", "a.json")))
            assertEquals(listOf("a.json"), files.names())
            assertContentEquals("{\"b\":1}".encodeToByteArray(), files.read("a.json"))
            files.remove("a.json")
            files.remove("a.json")
            assertEquals(emptyList(), files.names())
        }

    @Test
    fun aHomeThatCannotHoldTheFolderLosesTheRecordQuietly() =
        withHome { home ->
            // A file where the home should be: nothing can be created under it.
            SystemFileSystem.sink(home).close()
            val files = HostPresenceFiles(home)
            files.write("a.json", "{}".encodeToByteArray())
            assertEquals(emptyList(), files.names())
            assertNull(files.read("a.json"))
        }
}
