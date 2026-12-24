package cox.tui

import cox.protocol.COMMANDS
import cox.protocol.CommandRow
import cox.protocol.PermissionMode
import cox.protocol.SlashCommand
import cox.protocol.Submission
import cox.protocol.Tier
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** The archive's command tests (commands.rs). */
class SlashCommandsTest {
    private fun p(line: String) = SlashCommands.parse(line, Tier.CODE)

    private fun assertNotice(line: String) = assertIs<CommandAction.Notice>(p(line), line)

    @Test
    fun bangLinesRunAShellAndDoubleBangSharesIt() {
        assertEquals(CommandAction.Shell("ls -la", share = false), p("!ls -la"))
        assertEquals(CommandAction.Shell("git status", share = true), p("!! git status "))
        assertNotice("!")
        assertNotice("!! ")
        assertNull(p("plain text"))
    }

    @Test
    fun modeReachesTheCoreAsACommandAndIsInHelp() {
        val help = CommandText.help(Keymap.default())
        assertTrue(help.lines().any { it.startsWith("/mode ") }, help)
        assertEquals(
            CommandAction.Submit(Submission.Command(SlashCommand("mode", listOf("architect")))),
            p("/mode architect"),
        )
        assertNotice("/warp")
    }

    @Test
    fun helpHasAKeyLineForEveryContextAndALineForEveryCommand() {
        val lines = CommandText.help(Keymap.default()).lines()
        assertEquals(KeyContext.entries.size + COMMANDS.size, lines.size)
        assertTrue(lines.first().startsWith("idle     "), lines.first())
        assertTrue(lines.first().contains("Enter send"), lines.first())
    }

    // The archive's palette_lists_file_commands, minus the key presses: the palette, `/help` and the parser all read
    // the same rows, so a file command shows up in each and a built-in of its name still wins.
    @Test
    fun fileCommandsFollowTheBuiltInsInThePaletteHelpAndParser() {
        val review = CommandRow("review", "/review <pr>", "review a pull request")
        val shadow = CommandRow("model", "/model", "a file named like a built-in")
        val state = fresh()
        state.fileCommands = listOf(review, shadow)
        assertEquals("model", state.commands.first())
        assertEquals("review", state.commands.last())
        assertEquals(1, state.commands.count { it == "model" })
        val help = CommandText.help(Keymap.default(), state.fileCommands).lines()
        assertEquals("/review <pr>", help.last().substringBefore("  ").trimEnd())
        assertEquals(
            CommandAction.Submit(Submission.Command(SlashCommand("review", listOf("pr-1")))),
            SlashCommands.parse("/review pr-1", Tier.CODE, state.fileCommands),
        )
        assertNotice("/review pr-1")
        assertIs<CommandAction.Submit>(SlashCommands.parse("/model think", Tier.CODE, state.fileCommands))
    }

    @Test
    fun forkAndHandoffParseTheirArguments() {
        assertEquals(CommandAction.Fork(null), p("/fork"))
        assertEquals(CommandAction.Fork(3), p("/fork T3"))
        assertEquals(CommandAction.Fork(3), p("/fork 3"))
        assertNotice("/fork later")
        assertNotice("/fork 0")
        assertEquals(CommandAction.Handoff("ship the parser"), p("/handoff ship the parser"))
        assertNotice("/handoff")
    }

    @Test
    fun loopParsesIntervalPromptBudgetAndStop() {
        assertEquals(CommandAction.LoopStart(300.seconds, "fix the flaky test", null), p("/loop 5m fix the flaky test"))
        assertEquals(CommandAction.LoopStart(30.seconds, "ping", 2.5), p("/loop 30s ping --budget 2.5"))
        assertEquals(CommandAction.Screen.LoopStop, p("/loop stop"))
        assertNotice("/loop 5m")
        assertNotice("/loop soon go")
        assertEquals(2.seconds * 3600, SlashCommands.parseInterval("2h"))
        assertNull(SlashCommands.parseInterval("0"))
    }

    @Test
    fun loopRefusesABudgetItCannotHold() {
        assertEquals(CommandAction.LoopStart(30.seconds, "ping", 0.0), p("/loop 30s ping --budget 0"))
        // A NaN cap is never reached, so the loop would run on whatever it spends.
        assertNotice("/loop 30s ping --budget NaN")
        assertNotice("/loop 30s ping --budget Infinity")
        assertNotice("/loop 30s ping --budget -1")
        // An unreadable amount is not sent to the model as part of the prompt.
        assertNotice("/loop 30s ping --budget lots")
        assertNotice("/loop 30s ping --budget")
    }

    @Test
    fun anIntervalTooLongToCountIsRefusedRatherThanWrapped() {
        // Multiplied out, these wrap or overflow the tick counter, which made the loop fire on every tick.
        assertNull(SlashCommands.parseInterval("9223372036854775807h"))
        assertNull(SlashCommands.parseInterval("99999999999999h"))
        assertNull(SlashCommands.parseInterval("${Int.MAX_VALUE.toLong() + 1}"))
        assertEquals(Int.MAX_VALUE.seconds, SlashCommands.parseInterval("${Int.MAX_VALUE}"))
        assertNotice("/loop 99999999999999h ping")
    }

    @Test
    fun pluginNewParsesNameLangAndWith() {
        assertEquals(CommandAction.PluginNew("demo", null, emptyList()), p("/plugin new demo"))
        assertEquals(
            CommandAction.PluginNew("demo", "rust", listOf("status", "hook")),
            p("/plugin new demo --lang rust --with status,hook"),
        )
        assertNotice("/plugin new")
        assertNotice("/plugin")
    }

    @Test
    fun pluginUpdateRemoveListAndReload() {
        assertEquals(
            CommandAction.PluginUpdate(listOf("git-glance"), false, false, false),
            p("/plugin update git-glance"),
        )
        assertEquals(CommandAction.PluginUpdate(emptyList(), true, true, false), p("/plugin update --all --check"))
        assertEquals(
            CommandAction.PluginUpdate(listOf("git-glance"), false, false, true),
            p("/plugin update git-glance --rollback"),
        )
        assertNotice("/plugin update")
        assertNotice("/plugin update git-glance --all")
        assertEquals(CommandAction.PluginRemove("git-glance", false), p("/plugin remove git-glance"))
        assertEquals(CommandAction.PluginRemove("git-glance", true), p("/plugin remove git-glance --keep-data"))
        assertNotice("/plugin remove")
        assertEquals(CommandAction.PluginList(false), p("/plugin list"))
        assertEquals(CommandAction.PluginList(true), p("/plugin list --json"))
        assertEquals(CommandAction.Screen.PluginReload, p("/plugin reload"))
    }

    @Test
    fun permissionsModelAndEffort() {
        assertEquals(CommandAction.Mode(PermissionMode.PLAN), p("/permissions plan"))
        assertNotice("/permissions")
        assertNotice("/permissions yolo")
        assertEquals(CommandAction.Submit(Submission.SwitchModel(Tier.THINK, null)), p("/model think"))
        assertNotice("/effort maximal")
        assertEquals(CommandAction.Submit(Submission.SetEffort(null)), p("/effort"))
    }

    @Test
    fun autocompactNamesTheProjectConfigLayer() {
        assertEquals("compact_at = 0.75 (project config)", CommandText.autocompact(0.75, "project"))
        assertEquals("compact_at = 1 (user config)", CommandText.autocompact(1.0, "user"))
    }
}
