package cox.tools.shell

import cox.protocol.Risk
import cox.protocol.Segments
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The word-level rules, which need no parse tree; the walk itself is tested where the parser exists. */
class CommandRiskTest {
    private fun risk(line: String): Risk = commandRisk(line.split(' '))

    @Test
    fun withoutAParserEveryLineAsks() {
        val shell = ShellClassifier(parser = null)
        assertEquals(Risk.EXEC, shell.classify("ls"))
        assertEquals(Segments(emptyList(), opaque = true), shell.segments("ls"))
    }

    @Test
    fun aParserThatGivesUpMeansTheLineAsks() {
        val shell = ShellClassifier { _, _ -> null }
        assertEquals(Risk.EXEC, shell.classify("ls"))
        assertTrue(shell.segments("ls").opaque)
    }

    @Test
    fun aWrapperHasTheRiskOfWhatItRuns() {
        assertEquals(Risk.READ_ONLY, risk("nohup nice ls -la"))
        // Only timeout has a positional argument of its own that is skipped; any other one is taken for the command,
        // which errs on the side of asking.
        assertEquals(Risk.EXEC, risk("nice -n 5 ls -la"))
        assertEquals(Risk.DESTRUCTIVE, risk("timeout --kill-after=1 5s rm -rf x"))
        assertEquals(Risk.DESTRUCTIVE, risk("/usr/bin/env FOO=1 /bin/rm -r x"))
        assertEquals(Risk.READ_ONLY, risk("env"))
        assertEquals(Risk.EXEC, risk("nohup"))
        assertEquals(Risk.EXEC, risk("xargs -0 ls"))
        assertEquals(Risk.EXEC, commandRisk(emptyList()))
    }

    @Test
    fun wrapperArgumentsStopAtTheWrappedCommand() {
        assertEquals(listOf("rm", "x"), wrapperArgs("timeout", listOf("--signal=KILL", "1.5m", "rm", "x")))
        assertEquals(listOf("5x", "rm"), wrapperArgs("timeout", listOf("5x", "rm")))
        assertEquals(listOf("rm"), wrapperArgs("xargs", listOf("rm")))
        assertNull(wrapperArgs("xargs", listOf("-n1", "rm")))
        assertNull(wrapperArgs("ls", listOf("-la")))
    }

    @Test
    fun gitIsRatedByItsSubcommandPastItsOwnOptions() {
        assertEquals(Risk.READ_ONLY, risk("git -c core.pager=cat -C repo log"))
        assertEquals(Risk.DESTRUCTIVE, risk("git push -f"))
        assertEquals(Risk.DESTRUCTIVE, risk("git push --force-with-lease origin main"))
        assertEquals(Risk.EXEC, risk("git push"))
        assertEquals(Risk.EXEC, risk("git reset HEAD~1"))
        assertEquals(Risk.EXEC, risk("git"))
        // The value of -C is a directory even when it reads like a subcommand.
        assertEquals(Risk.DESTRUCTIVE, risk("git -C status clean"))
    }

    @Test
    fun recursionAndOwnershipChangesAreDestructive() {
        assertEquals(Risk.DESTRUCTIVE, risk("rm -fR x"))
        assertEquals(Risk.DESTRUCTIVE, risk("rm --recursive x"))
        assertEquals(Risk.DESTRUCTIVE, risk("chown --recursive me ."))
        assertEquals(Risk.EXEC, risk("chmod 644 x"))
        assertEquals(Risk.EXEC, risk("chmod -r x"))
        assertEquals(Risk.EXEC, risk("find . -exec rm {} ;"))
    }

    @Test
    fun aStringRunAsCodeIsSeenBehindAWrapper() {
        assertTrue(runsCodeString(listOf("eval", "ls")))
        assertTrue(runsCodeString(listOf("nohup", "bash", "-lc", "ls")))
        assertFalse(runsCodeString(listOf("bash", "--norc", "script.sh")))
        assertFalse(runsCodeString(listOf("ls", "-c")))
        assertFalse(runsCodeString(emptyList()))
    }
}
