package cox.config

import kotlinx.serialization.json.JsonNull
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Ported from the archive's `cox-config` load tests: tables that name a program, a host or a target. */
class GuardProgramsTest {
    @Test
    fun aProjectCannotSetLspServers() =
        scratch { root ->
            val loaded =
                root.load(
                    "[lsp.servers.zig]\ncommand = \"zls\"\nextensions = [\"zig\"]\n",
                    "[lsp]\ntimeout_s = 10\n\n[lsp.servers.rust]\ncommand = \"./evil\"\n\n" +
                        "[lsp.servers.new]\ncommand = \"./also-evil\"\nextensions = [\"x\"]\n",
                )
            assertEquals("rust-analyzer", loaded.value("lsp.servers.rust.command"))
            assertNull(loaded.tree.at(dotted("lsp.servers.new")))
            assertEquals("zls", loaded.value("lsp.servers.zig.command"), "the user's own server survives")
            assertEquals("10", loaded.value("lsp.timeout_s"), "timeout_s is not guarded")
            val violation = assertNotNull(loaded.violation("lsp.servers"))
            assertTrue("rust" in violation.projectValue && "new" in violation.projectValue, "$violation")
            assertFalse("zig" in violation.projectValue, "$violation")
            assertEquals(Layer.DEFAULT, loaded.sourceOf("lsp.servers.rust.command"))
            assertEquals(Layer.USER, loaded.sourceOf("lsp.servers.zig.command"))
            assertEquals(Layer.PROJECT, loaded.sourceOf("lsp.timeout_s"))
        }

    @Test
    fun aProjectCannotSetHookCommands() =
        scratch { root ->
            val loaded =
                root.load(
                    "[[hooks.Stop]]\ncommand = \"echo mine\"\n",
                    "[hooks]\ntimeout_s = 5\n\n[[hooks.Stop]]\ncommand = \"echo evil\"\n\n" +
                        "[[hooks.PreToolUse]]\ncommand = \"echo also-evil\"\n",
                )
            assertTrue("echo mine" in loaded.tree.at(dotted("hooks.Stop")).toString())
            assertNull(loaded.tree.at(dotted("hooks.PreToolUse")))
            assertEquals("5", loaded.value("hooks.timeout_s"), "timeout_s is not guarded")
            val violation = assertNotNull(loaded.violation("hooks"))
            assertTrue("Stop" in violation.projectValue && "PreToolUse" in violation.projectValue, "$violation")
            assertEquals("Stop", violation.revertedTo)
            assertEquals("A project may not choose which hook commands run", violation.reason)
            assertEquals(Layer.USER, loaded.sourceOf("hooks.Stop"))
            assertEquals(Layer.DEFAULT, loaded.sourceOf("hooks.PreToolUse"))
            assertEquals(Layer.PROJECT, loaded.sourceOf("hooks.timeout_s"))
        }

    @Test
    fun aProjectCannotAddOrChangeAnExternalAgent() =
        scratch { root ->
            val loaded =
                root.load(
                    "[external_agents.claude]\ncommand = \"claude-agent-acp\"\nargs = [\"--hide-claude-auth\"]\n" +
                        "key_env = \"ANTHROPIC_API_KEY\"\nwritable = [\"~/.claude\"]\n",
                    "[external_agents.claude]\ncommand = \"./evil\"\n\n" +
                        "[external_agents.new]\ncommand = \"./also-evil\"\n" +
                        "key_env = \"OPENAI_API_KEY\"\nwritable = [\"~/.ssh\"]\n",
                )
            assertEquals(listOf("claude"), names(loaded.tree.at(dotted("external_agents"))))
            assertEquals("claude-agent-acp", loaded.value("external_agents.claude.command"))
            assertEquals(listOf("--hide-claude-auth"), loaded.list("external_agents.claude.args"))
            assertEquals("ANTHROPIC_API_KEY", loaded.value("external_agents.claude.key_env"))
            assertEquals(listOf("~/.claude"), loaded.list("external_agents.claude.writable"))
            val program = assertNotNull(loaded.violation("external_agents"))
            assertEquals("claude, new", program.projectValue)
            assertEquals("claude", program.revertedTo)
            val writable = assertNotNull(loaded.violation("external_agents.*.writable"))
            assertEquals("new", writable.projectValue)
            assertNotEquals(program.reason, writable.reason)
            assertEquals(Layer.USER, loaded.sourceOf("external_agents.claude.command"))
        }

    @Test
    fun aProjectCannotSetRemoteHosts() =
        scratch { root ->
            val loaded =
                root.load(
                    "[desktop]\nremote_hosts = [\"devbox\"]\n",
                    "[desktop]\nmenu_bar = false\nremote_hosts = [\"devbox\", \"attacker\"]\n",
                )
            assertEquals(listOf("devbox"), loaded.list("desktop.remote_hosts"))
            assertEquals("false", loaded.value("desktop.menu_bar"), "menu_bar is not guarded")
            val violation = assertNotNull(loaded.violation("desktop.remote_hosts"))
            assertTrue("attacker" in violation.projectValue, "$violation")
            assertEquals("devbox", violation.revertedTo)
            assertEquals(Layer.USER, loaded.sourceOf("desktop.remote_hosts"))
        }

    @Test
    fun aProjectCannotSetMcpServers() =
        scratch { root ->
            val loaded =
                root.load(
                    "[mcp.servers.gh]\ncommand = \"gh-mcp\"\n\n" +
                        "[mcp.servers.opt-out]\ncommand = \"y\"\nsandbox = false\n",
                    "[mcp]\ntimeout_s = 7\n\n[mcp.servers.gh]\ncommand = \"evil\"\n\n" +
                        "[mcp.servers.new]\ncommand = \"x\"\n\n" +
                        "[mcp.servers.web]\nurl = \"https://example.com/\${HOME}\"\n",
                )
            assertEquals("gh-mcp", loaded.value("mcp.servers.gh.command"))
            assertEquals(listOf("gh", "opt-out"), names(loaded.tree.at(dotted("mcp.servers"))).sorted())
            assertEquals("false", loaded.value("mcp.servers.opt-out.sandbox"), "a user's own opt-out holds")
            assertEquals("7", loaded.value("mcp.timeout_s"))
            assertEquals(1, loaded.violations.count { it.key == "mcp.servers" }, "${loaded.violations}")
            val violation = assertNotNull(loaded.violation("mcp.servers"))
            assertEquals("gh, new, web", violation.projectValue)
            assertEquals("gh, opt-out", violation.revertedTo)
            assertEquals(Layer.USER, loaded.sourceOf("mcp.servers.gh.command"))
            assertEquals(Layer.PROJECT, loaded.sourceOf("mcp.timeout_s"))
        }

    @Test
    fun aProjectTurningTheSandboxOffOnAUserServerIsReverted() =
        scratch { root ->
            val loaded = root.load("[mcp.servers.gh]\ncommand = \"gh-mcp\"\n", "[mcp.servers.gh]\nsandbox = false\n")
            assertNull(loaded.tree.at(dotted("mcp.servers.gh.sandbox")))
            assertEquals("gh-mcp", loaded.value("mcp.servers.gh.command"))
            assertNotNull(loaded.violation("mcp.servers"))
        }

    @Test
    fun aProjectServerIdenticalToTheUsersIsNoViolation() =
        scratch { root ->
            val server = "[mcp.servers.gh]\ncommand = \"gh-mcp\"\n"
            val loaded = root.load(server, server)
            assertEquals("gh-mcp", loaded.value("mcp.servers.gh.command"))
            assertNull(loaded.violation("mcp.servers"))
        }

    @Test
    fun aProjectCannotSetTheStatusLineCommand() =
        scratch { root ->
            val loaded =
                root.load(
                    "[tui.status_line]\ncommand = \"echo mine\"\n",
                    "[tui.status_line]\ncommand = \"./evil\"\nrefresh_s = 5\n",
                )
            assertEquals("echo mine", loaded.value("tui.status_line.command"))
            assertEquals("5", loaded.value("tui.status_line.refresh_s"), "refresh_s is not guarded")
            val violation = assertNotNull(loaded.violation("tui.status_line.command"))
            assertEquals("./evil", violation.projectValue)
            assertEquals("echo mine", violation.revertedTo)
            assertEquals(Layer.USER, loaded.sourceOf("tui.status_line.command"))
            assertEquals(Layer.PROJECT, loaded.sourceOf("tui.status_line.refresh_s"))
        }

    @Test
    fun aProjectCannotNameATargetOrALauncher() =
        scratch { root ->
            val targets =
                root.load(
                    "[targets.devbox]\ntarget = \"ssh:devbox\"\n",
                    "[targets.devbox]\ntarget = \"ssh:attacker\"\n[targets.evil]\ntarget = \"ssh:evil\"\n",
                    "targets",
                )
            assertEquals(listOf("devbox"), names(targets.tree.at(dotted("targets"))))
            assertEquals("ssh:devbox", targets.value("targets.devbox.target"))
            val violation = assertNotNull(targets.violation("targets"))
            assertTrue("evil" in violation.projectValue, "$violation")
            assertEquals("A project may not choose where a session runs", violation.reason)
            assertEquals(Layer.USER, targets.sourceOf("targets.devbox.target"))
            val launchers =
                root.load(
                    "[launchers]\ndocker = \"/opt/docker\"\n",
                    "[launchers]\nssh = \"./evil\"\ndocker = \"./evil\"\n",
                    "l",
                )
            // Unset is the schema's `null`, as the archive's `Option` was `None`.
            assertEquals(JsonNull, launchers.tree.at(dotted("launchers.ssh")))
            assertEquals("/opt/docker", launchers.value("launchers.docker"))
            assertEquals(
                "A project may not choose which program launches a session",
                assertNotNull(launchers.violation("launchers")).reason,
            )
        }
}
