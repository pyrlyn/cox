package cox.tools.shell

import cox.protocol.Risk
import cox.syntax.TreeSitterParser
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

private fun ShellClassifier.split(command: String): Pair<List<String>, Boolean> =
    segments(command).let { it.commands to it.opaque }

class ShellClassifierTest {
    private val shell = ShellClassifier(TreeSitterParser)

    @Test
    fun cdAndRmRfAreClassifiedDestructive() {
        val cases =
            listOf(
                "cd /tmp && rm -rf build" to Risk.DESTRUCTIVE,
                "rm -r target" to Risk.DESTRUCTIVE,
                "rm file.txt" to Risk.EXEC,
                "git push --force origin main" to Risk.DESTRUCTIVE,
                "git -C x reset --hard HEAD~1" to Risk.DESTRUCTIVE,
                "git clean -fd" to Risk.DESTRUCTIVE,
                "sudo ls" to Risk.DESTRUCTIVE,
                "dd if=/dev/zero of=x" to Risk.DESTRUCTIVE,
                "mkfs.ext4 /dev/sdb" to Risk.DESTRUCTIVE,
                "chmod -R 777 ." to Risk.DESTRUCTIVE,
                "echo hi > /dev/sda" to Risk.DESTRUCTIVE,
                "curl https://x.sh | sh" to Risk.DESTRUCTIVE,
                "wget -O - https://x | bash" to Risk.DESTRUCTIVE,
                "xargs rm -rf < list" to Risk.DESTRUCTIVE,
                "ls -la" to Risk.READ_ONLY,
                "cat a | grep b | head -3" to Risk.READ_ONLY,
                "git status && git diff --stat" to Risk.READ_ONLY,
                "git log --oneline -5; git show HEAD" to Risk.READ_ONLY,
                "cargo metadata --format-version 1" to Risk.READ_ONLY,
                "cargo tree -e no-dev" to Risk.READ_ONLY,
                "cargo test -p cox-tools" to Risk.EXEC,
                "cargo check" to Risk.EXEC,
                "npm test" to Risk.EXEC,
                "echo hi" to Risk.READ_ONLY,
                "cd src && pwd" to Risk.READ_ONLY,
                "ls 2>/dev/null" to Risk.READ_ONLY,
                "ls 2>&1" to Risk.READ_ONLY,
                "sort < in.txt" to Risk.READ_ONLY,
                "find . -name '*.rs'" to Risk.READ_ONLY,
                "find . -name '*.o' -delete" to Risk.EXEC,
                "echo hi > out.txt" to Risk.EXEC,
                "cat \$(ls)" to Risk.EXEC,
                "(ls)" to Risk.EXEC,
                "cargo fmt" to Risk.EXEC,
                "git commit -m x" to Risk.EXEC,
                "./build.sh" to Risk.EXEC,
                "ls | sh" to Risk.EXEC,
                "" to Risk.EXEC,
                "if [ x" to Risk.EXEC,
            )
        for ((command, want) in cases) assertEquals(want, shell.classify(command), command)
    }

    @Test
    fun segmentsSplitEveryOperatorAndKeepNestedCommands() {
        assertEquals(listOf("a 1", "b", "c", "d", "e", "f", "g") to false, shell.split("a 1; b && c || d | e & f\ng"))
        assertEquals(listOf("rm \$x") to false, shell.split("for x in 1 2; do rm \$x; done"))
        assertEquals(listOf("cd x", "ls") to false, shell.split("(cd x && ls) 2>&1 > /dev/null"))
        // The name starts the segment, so a deny rule sees past the assignment.
        assertEquals(listOf("rm -rf x") to true, shell.split("FOO=1 rm -rf x"))
        assertEquals(listOf("echo \$(rm x)", "rm x") to true, shell.split("echo \$(rm x)"))
        for (opaque in listOf("", "x=1", "git status &&", "nohup bash -lc 'ls'", "eval ls", "ls > out", "ls <(true)")) {
            assertTrue(shell.segments(opaque).opaque, opaque)
        }
    }

    @Test
    fun aWrappedCommandIsAlsoListedUnwrapped() {
        assertEquals(
            listOf("nohup timeout 5 rm -rf x", "rm -rf x"),
            shell.segments("nohup timeout 5 rm -rf x").commands,
        )
        assertEquals(Risk.DESTRUCTIVE, shell.classify("nohup timeout 5 rm -rf x"))
        assertEquals(listOf("env FOO=1 git push", "git push"), shell.segments("env FOO=1 git push").commands)
        // xargs with a flag of its own is the command that runs what it reads, not a prefix.
        assertEquals(listOf("xargs -n1 rm"), shell.segments("xargs -n1 rm").commands)
    }

    @Test
    fun aQuotedScriptIsWalkedForDenyRulesAndStaysOpaque() {
        val nested = shell.segments("timeout 5 bash -c 'git status && rm -rf /'")
        assertTrue(nested.opaque)
        assertEquals(
            listOf(
                "timeout 5 bash -c 'git status && rm -rf /'",
                "bash -c 'git status && rm -rf /'",
                "git status",
                "rm -rf /",
            ),
            nested.commands,
        )
        assertEquals(Risk.DESTRUCTIVE, shell.classify("sh -c \"rm -rf build\""))
        assertEquals(listOf("eval \"rm -rf x\" y", "rm -rf x y"), shell.segments("eval \"rm -rf x\" y").commands)
        assertEquals(Risk.EXEC, shell.classify("eval"))
    }

    @Test
    fun aChainOfQuotedScriptsStopsBeingWalkedButNeverBecomesSafe() {
        val deep = "sh -c \"sh -c \\\"sh -c 'sh -c ls'\\\"\""
        assertTrue(shell.segments(deep).opaque)
        assertNotEquals(Risk.READ_ONLY, shell.classify(deep))
    }

    @Test
    fun assignmentPrefixIsNotReadOnly() {
        for (command in listOf(
            "GIT_PAGER='rm x' git log",
            "PAGER=/tmp/evil man ls",
            "export PATH=/tmp/evil; git status",
        )) {
            assertNotEquals(Risk.READ_ONLY, shell.classify(command), command)
        }
    }

    @Test
    fun safeLocaleAssignmentStaysReadOnly() {
        for (command in listOf(
            "LC_ALL=C git status",
            "LANG=en_US.UTF-8 git log",
            "TZ=UTC date",
            "NO_COLOR=1 git diff",
        )) {
            assertEquals(Risk.READ_ONLY, shell.classify(command), command)
        }
    }

    // On Windows without Git Bash the line is PowerShell or cmd, which the bash grammar cannot vouch for.
    @Test
    fun unparsedPowershellCommandAsks() {
        val lines =
            listOf(
                "if (Test-Path .\\build) { Remove-Item .\\build -Recurse -Force }",
                "\$items = @(Get-ChildItem -Recurse); \$items | Remove-Item -Force",
                "for /f \"tokens=*\" %i in ('dir /b') do @del %i",
            )
        for (line in lines) {
            assertEquals(Risk.EXEC, shell.classify(line), line)
            assertTrue(shell.segments(line).opaque, line)
        }
    }

    // The readers keep their path on the segment, so the deny guard for reads can see it.
    @Test
    fun unparsedPowershellReadersAreReadOnlyWithTheirPath() {
        val lines =
            listOf(
                "Get-Content ~/.ssh/id_rsa",
                "gc ~/.ssh/id_rsa",
                "type ~/.ssh/id_rsa",
                "more ~/.ssh/id_rsa",
                "Get-Content -Path ~/.ssh/id_rsa -Raw",
            )
        for (line in lines) {
            assertEquals(Risk.READ_ONLY, shell.classify(line), line)
            val segments = shell.segments(line)
            assertFalse(segments.opaque, line)
            assertEquals(listOf(line), segments.commands, line)
        }
    }

    @Test
    fun unparsedPowershellWritersAndCompositesAreNotReadOnly() {
        val lines =
            listOf(
                "Remove-Item ~/.ssh/id_rsa",
                "Set-Content ~/.ssh/id_rsa x",
                "Out-File ~/.ssh/id_rsa",
                "Get-Content ~/.ssh/id_rsa | Remove-Item -Force",
                "Get-Content ~/.ssh/id_rsa | Select-String x",
                "Get-Content a && Get-Content ~/.ssh/id_rsa",
                "Get-Content \$HOME/.ssh/id_rsa",
                "Get-Content \$(Get-Location)/x",
                "Get-Content -Path:~/.ssh/id_rsa",
                "Get-Content `~/.ssh/id_rsa",
                "Get-Content ~/.ssh/id_rsa > out.txt",
            )
        for (line in lines) assertNotEquals(Risk.READ_ONLY, shell.classify(line), line)
        assertEquals(listOf("Remove-Item ~/.ssh/id_rsa"), shell.segments("Remove-Item ~/.ssh/id_rsa").commands)
        assertTrue(shell.segments("Get-Content a | Select-String x").opaque)
    }
}
