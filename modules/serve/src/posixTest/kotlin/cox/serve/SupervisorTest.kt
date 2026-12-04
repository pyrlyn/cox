package cox.serve

import cox.protocol.SessionId
import fs.TempDir
import fs.readText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.writeString
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * Stands in for `cox serve --worker`: it logs every line, answers `open` with `resume`'s id (or a new one from its
 * pid, shaped as a ULID so it parses as a session id), and exits 0 on `end`. `crash` exits 3 after every `open`;
 * `crash-once` only the first time; `stubborn-once` ignores the first `end` it gets.
 */
private const val FAKE = """log="${'$'}1"; mode="${'$'}2"
while IFS= read -r line; do
  printf '%s\n' "${'$'}line" >> "${'$'}log"
  case "${'$'}line" in
    *'"method":"open"'*)
      s=${'$'}(printf '%s\n' "${'$'}line" | sed -n 's/.*"resume":"\([^"]*\)".*/\1/p')
      [ -n "${'$'}s" ] || s=${'$'}(printf '01J%023d' "${'$'}${'$'}")
      printf '{"type":"response","v":1,"id":1,"outcome":{"status":"ok","value":{"kind":"opened","value":{"session":"%s","blocks":[],"warnings":[]}}}}\n' "${'$'}s"
      case "${'$'}mode" in
        crash) exit 3 ;;
        crash-once) [ -e "${'$'}log.crashed" ] || { : > "${'$'}log.crashed"; exit 3; } ;;
      esac ;;
    *'"method":"end"'*)
      # mkdir is atomic, so exactly one of the workers ending at once wins.
      if [ "${'$'}mode" = stubborn-once ] && mkdir "${'$'}log.stubborn" 2>/dev/null; then
        exec tail -f /dev/null
      fi
      exit 0 ;;
  esac
done
"""

private val WAIT = 5.seconds

private class Fake : AutoCloseable {
    val dir = TempDir.create()

    init {
        SystemFileSystem.sink(Path(dir.path, "worker.sh")).buffered().use { it.writeString(FAKE) }
    }

    /** Run through `/bin/sh` so no freshly written file is executed. */
    fun supervisor(
        mode: String,
        scope: CoroutineScope,
    ): Supervisor {
        val args = listOf(Path(dir.path, "worker.sh").toString(), Path(dir.path, "log").toString(), mode)
        return Supervisor(
            Options.worker("/bin/sh").copy(args = args, grace = 300.milliseconds, maxRestartDelay = 10.milliseconds),
            scope,
        )
    }

    suspend fun open(
        sup: Supervisor,
        resume: SessionId? = null,
    ): SessionId = withTimeout(WAIT) { sup.open(dir.path.toString(), resume, "dark") }

    fun log(): List<String> = readText(Path(dir.path, "log")).lines().filter { it.isNotEmpty() }

    override fun close() = dir.close()
}

private suspend fun Supervisor.watchInTime() = withTimeout(WAIT) { watch() }

/** The supervisor's tests in the archive's `supervisor.rs`. */
class SupervisorTest {
    @Test
    fun aCrashedWorkerIsRestartedIdleWithResume() =
        runBlocking<Unit> {
            Fake().use { fake ->
                val sup = fake.supervisor("crash-once", this)
                val id = fake.open(sup)

                sup.watchInTime()
                assertEquals(listOf(id to Status.RESTARTING), sup.list())
                sup.watchInTime()
                assertEquals(listOf(id to Status.RUNNING), sup.list())

                // Ending flushes the fake's log: it reads its lines in order.
                assertEquals(0, withTimeout(WAIT) { sup.shutdown() })
                val log = fake.log()
                assertEquals(3, log.size, "$log")
                assertTrue(log[0].contains(""""resume":null"""), "$log")
                assertTrue(log[1].contains(""""resume":"$id""""), "$log")
                // Idle: nothing but `end` reached the restarted worker.
                assertTrue(log[2].contains(""""method":"end""""), "$log")
            }
        }

    @Test
    fun giveUpMarksTheSessionFailed() =
        runBlocking<Unit> {
            Fake().use { fake ->
                val sup = fake.supervisor("crash", this)
                val id = fake.open(sup)

                while (sup.list() != listOf(id to Status.FAILED)) sup.watchInTime()
                val log = fake.log()
                assertEquals(5, log.size, "the first open and four restarts: $log")
                assertEquals(4, log.count { it.contains(""""resume":"$id"""") })

                // Only an explicit open tries again, with a fresh failure count.
                assertEquals(id, fake.open(sup, id))
                assertEquals(listOf(id to Status.RUNNING), sup.list())
                sup.watchInTime()
                assertEquals(listOf(id to Status.RESTARTING), sup.list())
                withTimeout(WAIT) { sup.shutdown() }
            }
        }

    @Test
    fun shutdownEndsEveryWorker() =
        runBlocking<Unit> {
            Fake().use { fake ->
                val sup = fake.supervisor("stubborn-once", this)
                val ids = List(3) { fake.open(sup) }

                val started = TimeSource.Monotonic.markNow()
                assertEquals(1, withTimeout(WAIT) { sup.run {} }, "the stubborn one")
                assertTrue(started.elapsedNow() >= 300.milliseconds, "it got its grace")
                assertTrue(sup.list().isEmpty())
                val log = fake.log()
                for (id in ids) {
                    val end = """{"method":"end","params":{"session":"$id"}}"""
                    assertTrue(log.any { it.contains(end) }, "$id: $log")
                }
            }
        }

    @Test
    fun theCapRefusesTheSeventeenthOpen() =
        runBlocking<Unit> {
            Fake().use { fake ->
                val sup = fake.supervisor("idle", this)
                repeat(CAP) { fake.open(sup) }
                assertFailsWith<SuperviseException.Cap> { fake.open(sup) }
                assertEquals(CAP, sup.list().size)
                assertEquals(0, withTimeout(WAIT) { sup.shutdown() })
            }
        }
}
