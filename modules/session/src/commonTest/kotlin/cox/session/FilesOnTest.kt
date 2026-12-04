package cox.session

import cox.sandbox.testkit.FakeConfinedFiles
import cox.sandbox.testkit.FakeTree
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.test.runTest
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals

// Runs every block where it is dispatched and counts the dispatches, so a test can see a call moved to it.
private class Counting : CoroutineDispatcher() {
    var dispatched = 0

    override fun isDispatchNeeded(context: CoroutineContext): Boolean = true

    override fun dispatch(
        context: CoroutineContext,
        block: Runnable,
    ) {
        dispatched += 1
        block.run()
    }
}

class FilesOnTest {
    @Test
    fun everySuspendingCallRunsOnTheGivenDispatcher() =
        runTest {
            val roots = listOf("/w")
            val dispatcher = Counting()
            val files = FilesOn(FakeConfinedFiles(FakeTree().dir("/w")), dispatcher)
            files.write(roots, "/w/a.txt", "x".encodeToByteArray())
            val afterWrite = dispatcher.dispatched
            assertEquals("x", files.read(roots, "/w/a.txt").decodeToString())
            files.stage(roots, "/w/b.txt", "y".encodeToByteArray()).use { it.commit() }
            assertEquals(listOf("a.txt", "b.txt"), files.list(roots, "/w").map { it.name }.sorted())
            files.remove(roots, "/w/b.txt")
            assertEquals(true, afterWrite > 0)
            assertEquals(true, dispatcher.dispatched > afterWrite)
        }
}
