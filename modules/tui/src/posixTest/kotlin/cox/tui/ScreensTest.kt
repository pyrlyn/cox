package cox.tui

import cox.protocol.CallId
import cox.protocol.CoreError
import cox.protocol.Event
import cox.protocol.ItemId
import cox.protocol.ItemKind
import cox.protocol.Level
import cox.protocol.Risk
import cox.protocol.TaskId
import cox.protocol.Tier
import cox.protocol.ToolCall
import cox.render.Theme
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test

/** The archive's whole-screen snapshots: finished cells above the live region, as a user sees the terminal. */
class ScreensTest {
    private fun fixture(name: String) = "screens/screenshots__screen_$name.snap"

    @Test
    fun freshSessionWithAPromptTyped() {
        val state = screenshotScene()
        type(state, "explain how the agent loop assembles context")
        assertFixtureCorrected(fixture("fresh_session_with_a_prompt_typed"), shot(state))
    }

    @Test
    fun streamingReplyAfterAReadTool() {
        val state = screenshotScene()
        state.user("read src/loop.rs and summarize it")
        val turn = state.startTurn()
        val src =
            "//! The agent loop as a state machine.\n\npub fn step(&mut self, sub: Submission) -> Vec<Event> {\n" +
                "    self.turns.push(Turn::from(sub));\n    self.assemble_context()\n}\n"
        val call = state.tool("read", "src/loop.rs", Risk.READ_ONLY, src)
        state.toolDone(call, src)
        state.usage(turn, 18_400, 12_000, 0.07)
        state.reply(
            "The loop is a **state machine**: `Submission` in, `Event` out.\n\n- context is assembled per turn from " +
                "the instruction files and the last two turns verbatim\n- compaction never edits earlier turns in " +
                "place\n\n```rust\nlet events = session.step(Submission::UserTurn { text, .. });\n```\n\nNothing in " +
                "this file touches the network",
            false,
        )
        assertFixtureCorrected(fixture("streaming_reply_after_a_read_tool"), shot(state))
    }

    @Test
    fun finishedTurnWithThinkingCollapsedAndAFollowUp() {
        val state = screenshotScene()
        state.user("why does compaction keep the last two turns?")
        val turn = state.startTurn()
        val item = ItemId.new()
        state.ev(Event.ItemStarted(item, ItemKind.Thinking("", null)))
        state.ev(
            Event.ThinkingDelta(
                item,
                "The user wants the rationale, not the mechanism. plan.md D3 says the\nlast two turns are what the " +
                    "model is most likely to refer back to.\n",
            ),
        )
        state.ev(Event.ItemDone(item))
        state.reply(
            "Because the model refers back to them most: a summary of the turn it is answering would change the " +
                "answer. Everything older is replaced by one summary item.",
            true,
        )
        state.usage(turn, 21_000, 18_000, 0.05)
        state.endTurn(turn)
        type(state, "now add a test for it")
        assertFixtureCorrected(fixture("finished_turn_with_thinking_collapsed_and_a_follow_up"), shot(state))
    }

    @Test
    fun todoPanelAfterTheTodoTool() {
        val state = screenshotScene()
        state.user("plan the ledger work")
        val turn = state.startTurn()
        val call = state.tool("todo", "3 items", Risk.READ_ONLY, "")
        val items =
            """[{"id":"1","text":"read the cost ledger","state":"done"},""" +
                """{"id":"2","text":"add the cache-write column","state":"in_progress"},""" +
                """{"id":"3","text":"snapshot the status line","state":"pending"}]"""
        state.toolDone(
            call,
            "[x] 1: read the cost ledger\n[~] 2: add the cache-write column\n[ ] 3: snapshot the status line",
            Json.parseToJsonElement(items),
        )
        state.reply("Three steps; starting the second.", true)
        state.endTurn(turn)
        typeLine(state, "/todo")
        assertFixtureCorrected(fixture("todo_panel_after_the_todo_tool"), shot(state))
    }

    @Test
    fun runningBashToolWithBackgroundTasks() {
        val state = screenshotScene()
        for (label in listOf("explore: where is the ledger written", "shell: cargo clippy")) {
            state.ev(Event.TaskCreated(TaskId.new(), label, Tier.CHEAP))
        }
        state.user("build it")
        state.startTurn()
        val output = "   Compiling cox-protocol v0.1.0\n   Compiling cox-core v0.1.0\n   Compiling cox-tui v0.1.0\n"
        state.tool("bash", "cargo build --workspace", Risk.EXEC, output)
        repeat(23) { update(state, Msg.Tick) }
        assertFixtureCorrected(fixture("running_bash_tool_with_background_tasks"), shot(state))
    }

    @Test
    fun securityBannerWarningAndError() {
        val state = screenshotScene()
        state.user("append the host to /etc/hosts")
        val turn = state.startTurn()
        state.ev(Event.Notice(Level.SECURITY, "sandbox denied a write outside the workspace: /etc/hosts"))
        state.ev(Event.Notice(Level.WARN, "hook `lint` exited 1; skipped"))
        state.ev(Event.Error(CoreError.Budget(4.2, 4.0), fatal = false))
        state.endTurn(turn)
        assertFixtureCorrected(fixture("security_banner_warning_and_error"), shot(state))
    }

    @Test
    fun lightThemeReply() {
        val state = screenshotScene()
        state.theme = Theme.light()
        state.user("show me the provider trait")
        val turn = state.startTurn()
        state.reply(
            "Every provider implements one trait:\n\n```rust\n#[async_trait]\npub trait Provider: Send + Sync {\n" +
                "    async fn stream(&self, req: Request) -> Result<EventStream, ProviderError>;\n}\n```\n\n" +
                "The `Replay` and `Scripted` providers are what the tests use.",
            true,
        )
        state.usage(turn, 9_800, 9_000, 0.02)
        state.endTurn(turn)
        assertFixtureCorrected(fixture("light_theme_reply"), shot(state))
    }

    @Test
    fun helpOverlay() {
        val state = screenshotScene()
        state.user("what can I press here")
        val turn = state.startTurn()
        state.reply("Every key, grouped by context.", true)
        state.endTurn(turn)
        typeLine(state, "/help")
        assertFixtureCorrected(fixture("help_overlay"), shot(state))
    }

    @Test
    fun queuedMessagesAboveTheComposer() {
        val state = screenshotScene()
        state.user("start the build")
        state.startTurn()
        state.tool("bash", "cargo build --workspace", Risk.EXEC, "   Compiling cox-core v0.1.0\n")
        state.status.busy = true
        typeLine(state, "also run clippy after")
        typeLine(state, "and check the docs build")
        assertFixtureCorrected(fixture("queued_messages_above_the_composer"), shot(state))
    }
}

/** The tool card's three phases on the whole screen. */
class ToolCardScreensTest {
    private fun fixture(name: String) = "screens/screenshots__screen_$name.snap"

    @Test
    fun toolCardPending() {
        val state = screenshotScene()
        state.user("build it")
        state.startTurn()
        state.tool(
            "bash",
            "cargo build --workspace",
            Risk.EXEC,
            "   Compiling cox-protocol v0.1.0\n   Compiling cox-core v0.1.0\n",
        )
        repeat(23) { update(state, Msg.Tick) }
        assertFixtureCorrected(fixture("tool_card_pending"), shot(state))
    }

    @Test
    fun toolCardFolded() {
        val state = screenshotScene()
        state.user("list the tree")
        state.startTurn()
        val body = (1..20).joinToString("\n") { "src/file${it.toString().padStart(2, '0')}.rs" }
        val call = state.tool("bash", "seq 20", Risk.EXEC, body)
        state.toolDone(call, body)
        assertFixtureCorrected(fixture("tool_card_folded"), shot(state))
    }

    @Test
    fun toolCardError() {
        val state = screenshotScene()
        state.user("run the failing build")
        state.startTurn()
        val body = "error[E0308]: mismatched types\n --> src/loop.rs:9:9\n  |\n  = note: build failed"
        val id = CallId.new()
        val input = buildJsonObject { put("command", "cargo build") }
        state.ev(Event.ToolCallRequested(ToolCall(id, "bash", input, Risk.EXEC, "cargo build")))
        state.ev(Event.ToolCallOutput(id, body))
        state.toolDone(id, body, ok = false, durationMs = 41)
        assertFixtureCorrected(fixture("tool_card_error"), shot(state))
    }
}
