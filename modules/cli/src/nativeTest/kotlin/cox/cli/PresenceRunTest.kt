package cox.cli

import cox.store.testkit.withHome
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlin.test.Test
import kotlin.test.assertEquals

private const val HELLO = """
[[turn]]
text = "hello again"
"""

/** `cox run -p` opens through the session assembly, so it keeps a presence record for as long as it runs. */
class PresenceRunTest {
    @Test
    fun aHeadlessRunWritesItsRecordAndTakesItAwayAtTheEnd() =
        withHome { root ->
            val scratch = Scratch(root)
            scratch.write(Path(scratch.cwd, "scenario.toml"), HELLO)
            val environment = mapOf("COX_PROVIDER" to "scripted", "COX_SCENARIO" to "scenario.toml")
            val ran = scratch.cox("run", "-p", "hi", environment = environment)
            assertEquals(EXIT_OK, ran.exit, ran.err.toString())
            // Nothing but the run's own record ever made the folder, and its end took the record away.
            assertEquals(emptyList(), SystemFileSystem.list(Path(scratch.home, "presence")))
        }
}
