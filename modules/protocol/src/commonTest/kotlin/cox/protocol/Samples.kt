package cox.protocol

import cox.pluginapi.Advice
import cox.pluginapi.Answer
import cox.pluginapi.DecidePoint
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** A fixed, valid ULID for tests that compare exact text. */
internal const val FIXED_ULID = "01ARZ3NDEKTSV4RRFFQ69G5FAV"

internal fun sampleUsage(): Usage =
    Usage(
        inputTokens = 100,
        outputTokens = 20,
        cacheReadTokens = 30,
        cacheWriteTokens = 5,
        estimated = false,
        costUsd = 0.01,
        latencyMs = 250,
    )

private fun sampleCall(
    name: String = "read",
    risk: Risk = Risk.READ_ONLY,
): ToolCall =
    ToolCall(
        id = CallId.new(),
        name = name,
        input = JsonObject(mapOf("path" to JsonPrimitive("a.rs"))),
        risk = risk,
        subject = "a.rs",
    )

private fun sampleResult(): ToolResult = ToolResult(ok = true, visible = "done", bytes = 4, durationMs = 10)

/** One value per `Event` variant. */
internal fun allEvents(): List<Event> =
    listOf(
        Event.SessionStarted(SessionId.new(), "deadbeef", "/tmp"),
        Event.TurnStarted(TurnId.new(), 1, Job.Main, Tier.CODE, ModelId("claude-sonnet-5")),
        Event.ItemStarted(ItemId.new(), ItemKind.UserMessage("hi", emptyList())),
        Event.TextDelta(ItemId.new(), "chunk"),
        Event.ThinkingDelta(ItemId.new(), "chunk"),
        Event.ThinkingDone(ItemId.new(), 12_000),
        Event.ToolCallRequested(sampleCall()),
        Event.ApprovalRequired(
            call = sampleCall("bash", Risk.EXEC).copy(input = JsonNull, segments = Segments(listOf("ls"), true)),
            why = Why.Risk(Risk.EXEC),
            source = Source(SessionId.new(), "explore-2", "explore"),
        ),
        Event.QuestionAsked(CallId.new(), "which?", listOf("a"), null),
        Event.ApprovalDecided(CallId.new(), Decision.Allow, DecidedBy.USER),
        Event.GrantRevoked("bash", "git push"),
        Event.ToolCallOutput(CallId.new(), "stdout line"),
        Event.ToolCallDone(CallId.new(), sampleResult()),
        Event.ItemDone(ItemId.new()),
        Event.Usage(TurnId.new(), sampleUsage()),
        Event.ContextBreakdown(TurnId.new(), ContextBreakdown(200_000, 900, 100, 500, 200, 100, 0)),
        Event.Compacted(ItemId.new(), listOf(ItemId.new()), 1000, 200, CompactReason.PRE_CALL),
        Event.RepoMapBuilt(ArchiveId.new(), 2048, RepoMapReason.SESSION_START),
        Event.Checkpoint(TurnId.new(), CallId.new(), listOf(CheckpointFile("/w/a.rs", CheckpointKind.PRE))),
        Event.Rewound(
            toTurn = 2,
            code = true,
            conversation = false,
            restored = listOf("a.rs"),
            skipped = listOf(SkippedFile("b.rs", SkipReason.TooLarge), SkippedFile("c.rs", SkipReason.Failed("io"))),
        ),
        Event.TaskCreated(TaskId.new(), "explore", Tier.CHEAP),
        Event.TaskCompleted(TaskId.new(), ItemId.new(), 0.002, 0, ArchiveId.new()),
        Event.ModelSwitched(Tier.CODE, ModelId("claude-sonnet-5"), ModelId("claude-opus-5")),
        Event.StateChanged(PermissionMode.PLAN, Effort.LOW),
        Event.ModeChanged(Mode.ARCHITECT, PermissionMode.PLAN),
        Event.TitleSet("Fix the ledger", false),
        Event.TitleSet("Mine", true),
        Event.Advised(DecidePoint.Route, "jev", Advice(Answer.Choice(listOf(0u)), 0.9), applied = true),
        Event.Notice(Level.WARN, "hook skipped"),
        Event.TurnDone(TurnId.new(), StopReason.EndTurn),
        Event.Error(CoreError.Interrupted, false),
        Event.TaskMessage(TaskId.new(), TaskId.new(), 1, "ping"),
    )

/** One value per `Submission` variant, with the `Option` cases both ways. */
internal fun allSubmissions(): List<Submission> =
    listOf(
        Submission.UserTurn("fix the bug", emptyList(), false),
        Submission.Approve(CallId.new(), Decision.Deny("no")),
        Submission.Answer(CallId.new(), "yes"),
        Submission.Answer(CallId.new(), null),
        Submission.Interrupt,
        Submission.Compact("auth flow"),
        Submission.SwitchModel(Tier.CODE, ModelId("claude-opus-5")),
        Submission.SetEffort(Effort.XHIGH),
        Submission.SetPermissionMode(PermissionMode.PLAN),
        Submission.RevokeGrant("bash", "git push"),
        Submission.Command(SlashCommand("compact", emptyList())),
        Submission.HookResult("pre-tool-use", HookOutcome.Continue),
        Submission.Rewind(2, code = true, conversation = true),
        Submission.RevertFile("src/a.rs", 2),
        Submission.RevertHunk("src/a.rs", 2, 1, "0123456789abcdef"),
        Submission.Background(CallId.new()),
        Submission.UserShell("ls", true),
        Submission.UserAgent("explore", "find the router"),
        Submission.Redo,
        Submission.Shutdown,
        Submission.Rename("Fix the ledger"),
        Submission.TaskMessage(TaskId.new(), null, 0, "follow up"),
    )
