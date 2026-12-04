package cox.tools.shell

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val GIT = "C:/Program Files/Git/cmd/git.exe"
private const val GIT_BASH = "C:/Program Files/Git/bin/bash.exe"
private const val PWSH = "C:/Program Files/PowerShell/7/pwsh.exe"
private const val WINPS = "C:/Windows/System32/WindowsPowerShell/v1.0/powershell.exe"
private const val WSL = "C:/Windows/System32/bash.exe"

/** A machine with these files and this `PATH` (name to program). */
private class Fake(
    private val files: Set<String>,
    private val path: Map<String, String>,
) : ShellLookup {
    constructor(files: List<String>, vararg path: Pair<String, String>) : this(files.toSet(), path.toMap())

    override fun isFile(path: String): Boolean = path in files

    override fun onPath(name: String): String? = path[name]
}

class ShellTest {
    private fun win(fake: Fake): String? = resolveShell("sh", ShellHost.WINDOWS, fake)

    @Test
    fun windowsShellResolutionFollowsTheChosenOrder() {
        val all =
            Fake(
                listOf(GIT_BASH),
                "git.exe" to GIT,
                "pwsh.exe" to PWSH,
                "powershell.exe" to WINPS,
                "bash.exe" to WSL,
            )
        assertEquals(GIT_BASH, win(all))
        assertEquals(GIT_BASH, resolveShell("bash", ShellHost.WINDOWS, all))
        // `git.exe` under `mingw64\bin` finds the same `bash.exe`.
        val mingw = Fake(listOf(GIT_BASH), "git.exe" to "C:/Program Files/Git/mingw64/bin/git.exe")
        assertEquals(GIT_BASH, win(mingw))
        // No Git Bash: `pwsh`, then Windows PowerShell; the WSL launcher on `PATH` is never taken for Git Bash.
        val noGit = Fake(emptyList(), "pwsh.exe" to PWSH, "powershell.exe" to WINPS, "bash.exe" to WSL)
        assertEquals(PWSH, win(noGit))
        assertNull(resolveShell("bash", ShellHost.WINDOWS, noGit))
        assertEquals(WINPS, win(Fake(emptyList(), "powershell.exe" to WINPS)))
        assertNull(win(Fake(emptyList())))
        // Any other named shell is `<name>.exe` on `PATH`.
        assertEquals(PWSH, resolveShell("pwsh", ShellHost.WINDOWS, noGit))
        assertNull(resolveShell("zsh", ShellHost.WINDOWS, noGit))
        assertEquals("PATH", searchedPlaces(ShellHost.WINDOWS))
    }

    @Test
    fun unixShellResolutionIgnoresPath() {
        val fake = Fake(listOf("/usr/bin/zsh"), "zsh" to "/work/evil/zsh")

        assertEquals("/usr/bin/zsh", resolveShell("zsh", ShellHost.UNIX, fake))
        assertNull(resolveShell("fish", ShellHost.UNIX, fake))
        assertEquals("/bin, /usr/bin, /usr/local/bin, /opt/homebrew/bin", searchedPlaces(ShellHost.UNIX))
    }

    @Test
    fun toolDescriptionNamesTheWindowsDefaultShell() {
        val git = Fake(listOf(GIT_BASH), "git.exe" to GIT, "powershell.exe" to WINPS)
        assertEquals("Git Bash (`bash`)", defaultShellLabel(ShellHost.WINDOWS, git))
        val ps = Fake(emptyList(), "powershell.exe" to WINPS)
        assertTrue(
            "PowerShell (`powershell`" in defaultShellLabel(ShellHost.WINDOWS, ps),
            defaultShellLabel(ShellHost.WINDOWS, ps),
        )
        assertEquals("`sh`", defaultShellLabel(ShellHost.UNIX, ps))
        assertEquals(
            "no shell: neither Git Bash nor PowerShell is installed",
            defaultShellLabel(ShellHost.WINDOWS, Fake(emptyList())),
        )
    }

    @Test
    fun gitBashIsFoundFromABackslashPathToo() {
        val bash = "C:\\Program Files\\Git\\bin\\bash.exe"
        val fake = Fake(listOf(bash), "git.exe" to "C:\\Program Files\\Git\\cmd\\git.exe")

        assertEquals(bash, win(fake))
    }
}
