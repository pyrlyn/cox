package cox.pluginhost

import cox.pluginapi.AgentMode
import cox.pluginapi.ExternalAgentDecl
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A disk of [entries] by path, with the executables in [executables]. */
internal class TableFiles(
    private val entries: Map<String, ProgramEntry> = emptyMap(),
    private val executables: Set<String> = emptySet(),
) : ProgramFiles {
    override fun entry(path: String): ProgramEntry? = entries[path]

    override fun isExecutable(path: String): Boolean = path in executables
}

class ExternalAgentCommandTest {
    private val pkg = "/pkg"

    private fun decl(command: String) =
        ExternalAgentDecl(
            name = "cursor",
            command = command,
            args = listOf("acp"),
            mode = AgentMode.Acp,
            keyEnv = "CURSOR_API_KEY",
        )

    private val wrap = { program: String, args: List<String> -> listOf("sandbox-exec", "-p", program) + args }

    @Test
    fun resolvedCommandRunsTheWrapNotTheProgram() {
        val agent = ExternalAgentCommand.resolve("cur", pkg, decl("agent"), TableFiles(), wrap)
        assertEquals(listOf("sandbox-exec", "-p", "agent", "acp"), agent.argv)
        assertEquals("cur" to "cursor", agent.plugin to agent.name)
        assertEquals(AgentMode.Acp to "CURSOR_API_KEY", agent.mode to agent.keyEnv)
        assertEquals("plugin cur", agent.origin)
        assertEquals("agent acp · key CURSOR_API_KEY · network", agent.launchLine())
    }

    @Test
    fun wrapFailureRefusesTheAgent() {
        val refused =
            assertFailsWith<ExternalAgentException> {
                ExternalAgentCommand.resolve("cur", pkg, decl("agent"), TableFiles()) { _, _ ->
                    throw ExternalAgentException("no sandbox backend on this host")
                }
            }
        assertEquals("cannot run under the sandbox: no sandbox backend on this host", refused.message)
        assertFailsWith<ExternalAgentException> {
            ExternalAgentCommand.resolve("cur", pkg, decl("agent"), TableFiles()) { _, _ -> emptyList() }
        }
    }

    @Test
    fun inPackageProgramResolvesInsideThePackage() {
        val files = TableFiles(mapOf("/pkg/bin" to ProgramEntry.DIR, "/pkg/bin/agent" to ProgramEntry.FILE))
        val agent = ExternalAgentCommand.resolve("cur", pkg, decl("bin/agent"), files, wrap)
        assertEquals("/pkg/bin/agent", agent.argv[2])
        assertNull(agent.missingCli(null, files), "an in-package program is never looked up on PATH")
        var asked = false
        val missing =
            assertFailsWith<ExternalAgentException> {
                ExternalAgentCommand.resolve("cur", pkg, decl("bin/gone"), files) { p, a ->
                    asked = true
                    wrap(p, a)
                }
            }
        assertTrue("/pkg/bin/gone" in missing.message.orEmpty(), missing.message)
        assertFalse(asked, "a program that does not resolve never reaches the wrap")
    }

    @Test
    fun missingCliIsAPathNameFoundInNoDirectory() {
        val agent = ExternalAgentCommand.resolve("cur", pkg, decl("agent"), TableFiles(), wrap)
        assertEquals("agent", agent.missingCli("/bin:/usr/bin", TableFiles()))
        assertEquals("agent", agent.missingCli(null, TableFiles()))
        val there = TableFiles(executables = setOf("/usr/bin/agent"))
        assertNull(agent.missingCli("/bin:/usr/bin", there))
    }

    @Test
    fun symlinkedOrEscapingProgramIsRefused() {
        val files = TableFiles(mapOf("/pkg/bin" to ProgramEntry.DIR, "/pkg/bin/server" to ProgramEntry.LINK))
        val link = assertFailsWith<ExternalAgentException> { packageProgram(pkg, "bin/server", files) }
        assertTrue("symlink" in link.message.orEmpty(), link.message)
        val linkedDir = TableFiles(mapOf("/pkg/bin" to ProgramEntry.LINK))
        assertFailsWith<ExternalAgentException> { packageProgram(pkg, "bin/server", linkedDir) }
        assertFailsWith<ExternalAgentException> { packageProgram(pkg, "../outside", files) }
        assertFailsWith<ExternalAgentException> { packageProgram(pkg, "/bin/sh", files) }
        val dir = assertFailsWith<ExternalAgentException> { packageProgram(pkg, "./bin", files) }
        assertEquals("/pkg/bin is not a file", dir.message)
        assertEquals("npx", packageProgram(pkg, "npx", files))
    }
}
