package cox.core

import cox.protocol.Attachment
import cox.protocol.CallId
import cox.protocol.Content
import cox.protocol.Effort
import cox.protocol.Event
import cox.protocol.ItemId
import cox.protocol.ItemKind
import cox.protocol.Job
import cox.protocol.Level
import cox.protocol.Message
import cox.protocol.ModelId
import cox.protocol.PermissionMode
import cox.protocol.ProviderId
import cox.protocol.Request
import cox.protocol.Role
import cox.protocol.StopReason
import cox.protocol.Thinking
import cox.protocol.Tier
import cox.protocol.TurnId
import cox.protocol.Usage
import cox.tokens.IMAGE_TOKEN_ESTIMATE
import cox.tokens.estimate
import kotlinx.coroutines.test.runTest
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The request a provider call sends, and the fold that produces its messages. */
class ContextTest {
    private val route =
        Route(
            Tier.CODE,
            ProviderId.Anthropic,
            ModelId(CODE_MODEL),
            Effort.MEDIUM,
            Thinking.ADAPTIVE,
            maxTokens = MAX_TOKENS,
        )

    private fun attach(
        name: String,
        mediaType: String,
        bytes: ByteArray,
    ): Attachment = Attachment(name, mediaType, Base64.encode(bytes))

    private fun user(text: String): Message = Message(Role.USER, listOf(Content.Text(text)))

    private fun assemble(
        messages: List<Message>,
        mode: PermissionMode = PermissionMode.DEFAULT,
    ): Request =
        Context.assemble(
            messages,
            route,
            offeredTools(STUB_TOOLS.map { it.spec }),
            Surroundings(CWD, date = "2026-12-03", mode = mode),
        )

    @Test
    fun theRequestCarriesTheRouteAndFourSystemBlocks() {
        val request = assemble(listOf(user("hi")), PermissionMode.PLAN)

        assertEquals(Job.Main to route.model, request.job to request.model)
        assertEquals(
            Triple(route.effort, route.thinking, route.maxTokens),
            Triple(request.effort, request.thinking, request.maxTokens),
        )
        assertEquals(listOf("echo", "shell", "slow", "touch"), request.tools.map { it.name })
        assertEquals(listOf(true, true, true, false), request.system.map { it.cache })
        assertEquals(Context.PROMPT, request.system[1].text)
        assertEquals("date=2026-12-03\ncwd=$CWD\npermission_mode=Plan\n", request.system.last().text)
        assertTrue(request.system[0].text.startsWith("[{\"name\":\"echo\""), request.system[0].text)
    }

    @Test
    fun instructionFilesThenSkillsThenMemoryFillTheInstructionsBlock() {
        val head = assemble(emptyList()).system[2].text
        val block = "# Instructions\n## AGENTS.md\nBe terse.\n"
        val index = "# Skills\n- a: b\n"

        fun two(stable: Stable) =
            Context
                .assemble(
                    emptyList(),
                    route,
                    emptyList(),
                    Surroundings(CWD, date = "d", mode = PermissionMode.DEFAULT),
                    stable,
                ).system[2]
                .text
        assertEquals("$head\n$block\n$index", two(Stable(block, index)))
        assertEquals("$head\n$index", two(Stable(skillsIndex = index)))
        val facts = "Memory index:\n- auth-flow: Login goes through auth.rs.\n"
        assertEquals("$head\n$block\n$index\n$facts", two(Stable(block, index, facts)))
        assertEquals("$head\n$facts", two(Stable(memoryIndex = facts)))
        val map = "<repo_map>\nsrc/a.rs\n  1-1: fn a()\n</repo_map>"
        val mapped = Stable(block, index, facts, repoMap = "src/a.rs\n  1-1: fn a()\n")
        assertEquals("$head\n$block\n$index\n$facts\n$map", two(mapped))
        assertEquals("$head\n$block", two(Stable(instructions = block)))
        assertEquals(head, two(Stable()))
    }

    @Test
    fun everythingThatChangesSitsBehindTheLastSystemBreakpoint() {
        val first = assemble(listOf(user("one")))
        val later =
            assemble(
                listOf(user("one"), Message(Role.ASSISTANT, listOf(Content.Text("a"))), user("two")),
                PermissionMode.AUTO,
            )

        // The cached prefix is byte for byte the same from call to call.
        assertEquals(first.system.take(STABLE_BLOCKS), later.system.take(STABLE_BLOCKS))
        assertEquals(listOf(2, 4), first.cacheBreakpoints)
        assertEquals(listOf(2, 5, 6), later.cacheBreakpoints)
        assertEquals(listOf(2), assemble(emptyList()).cacheBreakpoints)
    }

    // The archive's plan (PR #490): one mark after the stable system blocks, then the previous and the newest message.
    @Test
    fun theBreakpointsStayAscendingInRangeAndAtMostThree() {
        assertEquals(listOf(2), Context.breakpoints(SYSTEM_BLOCKS, 0))
        assertEquals(listOf(2, 4), Context.breakpoints(SYSTEM_BLOCKS, 1))
        assertEquals(listOf(2, 4, 5), Context.breakpoints(SYSTEM_BLOCKS, 2))
        assertEquals(listOf(2, 12, 13), Context.breakpoints(SYSTEM_BLOCKS, 10))
        for (messages in 0..MANY_MESSAGES) {
            val marks = Context.breakpoints(SYSTEM_BLOCKS, messages)
            assertTrue(marks.size <= MAX_MARKS, "$messages: $marks")
            assertEquals(marks.sorted().distinct(), marks)
            assertTrue(marks.all { it in 0 until SYSTEM_BLOCKS + messages }, "$messages: $marks")
        }
    }

    @Test
    fun theSystemBreakpointNamesACachedBlockAndTheLastOneTheNewestMessage() {
        val request = assemble(listOf(user("one"), Message(Role.ASSISTANT, listOf(Content.Text("ok"))), user("two")))

        assertTrue(request.system[request.cacheBreakpoints.first()].cache)
        assertEquals(request.system.size + request.messages.lastIndex, request.cacheBreakpoints.last())
    }

    @Test
    fun aTextFileJoinsTheMessageAsATaggedBlockAfterTheText() {
        val notes = attach("notes \"v2\".md", "Text/Markdown", "# hi".encodeToByteArray())
        val shot = attach("shot.png", "image/PNG", PNG)

        val content = Context.attachedContent("look", listOf(notes, shot))

        assertEquals(
            listOf(
                Content.Image("image/png", shot.dataB64),
                Content.Text("look"),
                Content.Text(
                    "<attachment name=\"notes \\\"v2\\\".md\" media_type=\"text/markdown\">\n# hi\n</attachment>",
                ),
            ),
            content,
        )
    }

    @Test
    fun whatCannotBeSentIsHeldBackWithItsReason() {
        val notes = attach("notes.md", "text/markdown", "# hi".encodeToByteArray())
        val files =
            listOf(attach("shot.png", "image/png", PNG), attach("a.bin", "application/octet-stream", NOT_UTF8), notes)

        val (kept, held) = Context.admit(files, ModelId("qwen3"), images = false)

        assertEquals(listOf(notes), kept)
        assertEquals(
            listOf(
                "attachment \"shot.png\" not sent: qwen3 does not take images on this provider " +
                    "(a chat-api model opts in with `images = true` on its `models` entry)",
                "attachment \"a.bin\" not sent: application/octet-stream is neither " +
                    "a png/jpeg/gif/webp image nor UTF-8 text",
            ),
            held,
        )
    }

    @Test
    fun anImageGoesWhenTheModelTakesImages() {
        val files =
            listOf(
                attach("shot.png", "image/PNG", PNG),
                attach("notes.md", "text/markdown", "# hi".encodeToByteArray()),
            )

        val (kept, held) = Context.admit(files, route.model, images = true)

        assertEquals(files to emptyList(), kept to held)
    }

    // A broken image is refused even on a wire that takes images, and the notice names the file and the reason.
    @Test
    fun anImageTheCheckRefusesIsDroppedWithItsReason() {
        val files =
            listOf(attach("fake.png", "image/png", JPEG), attach("text.png", "image/png", "hello".encodeToByteArray()))

        val (kept, held) = Context.admit(files, route.model, images = true)

        assertEquals(emptyList(), kept)
        assertEquals(
            listOf(
                "attachment \"fake.png\" dropped: declared image/png, but the bytes are image/jpeg",
                "attachment \"text.png\" dropped: not a PNG, JPEG, GIF or WebP image",
            ),
            held,
        )
    }

    @Test
    fun anAttachedImageLeadsTheMessageTheProviderGets() =
        runTest {
            val opened = open(scenario("text_only"))
            val shot = attach("shot.png", "image/png", PNG)
            opened.session.submit(userTurn("look", attachments = listOf(shot)))

            val events = opened.session.events.drain()

            assertEquals(0, events.count { it is Event.Notice })
            assertEquals(
                listOf(Content.Image("image/png", shot.dataB64), Content.Text("look")),
                opened.session
                    .history()
                    .first()
                    .content,
            )
        }

    @Test
    fun aHeldAttachmentIsAWarningAndTheTextStillGoes() =
        runTest {
            val opened = open(scenario("text_only"))
            val files =
                listOf(
                    attach("a.bin", "application/octet-stream", NOT_UTF8),
                    attach("n.md", "text/markdown", "x".encodeToByteArray()),
                )
            opened.session.submit(userTurn("look", attachments = files))

            val events = opened.session.events.drain()
            val sent = events.filterIsInstance<Event.ItemStarted>().first().kind as ItemKind.UserMessage

            assertEquals(listOf(files[1]), sent.attachments)
            assertEquals(1, events.count { it is Event.Notice && it.level == Level.WARN && "a.bin" in it.text })
            assertEquals(
                2,
                opened.session
                    .history()
                    .first()
                    .content.size,
            )
            assertEquals(
                opened.session.history(),
                History.of(opened.store.rolloutRead(opened.session.id).events).messages,
            )
        }

    @Test
    fun theSplitSumsToTheEstimate() {
        val result = Content.ToolResult(CallId.new(), "x".repeat(LONG_RESULT), isError = false)
        val request = assemble(listOf(user("one"), Message(Role.USER, listOf(result))))
        val total = estimate(request).tokens
        val cached =
            Usage(1, 1, cacheReadTokens = CACHED, cacheWriteTokens = 0, estimated = false, costUsd = 0.0, latencyMs = 0)

        val split = Context.breakdown(request, total, window = CODE_WINDOW, lastUsage = cached)

        assertEquals(total, split.system + split.tools + split.instructions + split.history)
        assertTrue(split.system > 0 && split.tools > 0 && split.instructions > 0, "$split")
        assertTrue(split.history > split.tools, "the long result dominates: $split")
        assertEquals(Triple(total, CODE_WINDOW, CACHED), Triple(split.total, split.window, split.cached))
    }

    @Test
    fun anImageIsChargedToTheConversation() {
        val image = Message(Role.USER, listOf(Content.Image("image/png", Base64.encode(PNG))))
        val without = assemble(listOf(user("one")))
        val with = assemble(listOf(user("one"), image))

        val before = Context.breakdown(without, estimate(without).tokens, window = null, lastUsage = null)
        val after = Context.breakdown(with, estimate(with).tokens, window = null, lastUsage = null)

        assertTrue(after.history - before.history >= IMAGE_TOKEN_ESTIMATE, "$before then $after")
        assertEquals(after.total, after.system + after.tools + after.instructions + after.history)
        assertEquals(null to 0, after.window to after.cached)
    }

    @Test
    fun theFoldPutsEveryEventWhereTheModelWillReadIt() {
        val user = ItemId.new()
        val reply = ItemId.new()
        val shown = ItemId.new()
        val turn = TurnId.new()
        val events =
            listOf(
                Event.TurnStarted(turn, seq = 3, Job.Main, Tier.CODE, ModelId(CODE_MODEL)),
                Event.ItemStarted(user, ItemKind.UserMessage("hi", emptyList())),
                Event.ItemDone(user),
                Event.ItemStarted(shown, ItemKind.Thinking("", null)),
                Event.ThinkingDelta(shown, "hm"),
                Event.ItemDone(shown),
                Event.ItemStarted(reply, ItemKind.AssistantMessage("")),
                Event.TextDelta(reply, "hel"),
                Event.TextDelta(reply, "lo"),
                Event.Notice(Level.INFO, "not for the model"),
                Event.ItemDone(reply),
                Event.TurnDone(turn, StopReason.EndTurn),
            )

        val history = History.of(events)

        assertEquals(listOf(user("hi"), Message(Role.ASSISTANT, listOf(Content.Text("hello")))), history.messages)
        assertEquals(3, history.turns)
        assertEquals(0, history.turnStart)
        assertEquals(null, history.permissionMode)
        // A background job's turn is not a turn of the conversation.
        history.apply(Event.TurnStarted(TurnId.new(), seq = 9, Job.Title, Tier.CHEAP, ModelId("m")))
        assertEquals(3, history.turns)
    }

    @Test
    fun anItemThatNeverFinishedIsNotInTheConversation() {
        val user = ItemId.new()
        val reply = ItemId.new()
        val turn = TurnId.new()
        val events =
            listOf(
                Event.TurnStarted(turn, seq = 1, Job.Main, Tier.CODE, ModelId(CODE_MODEL)),
                Event.ItemStarted(user, ItemKind.UserMessage("hi", emptyList())),
                Event.ItemDone(user),
                Event.ItemStarted(reply, ItemKind.AssistantMessage("")),
                Event.TextDelta(reply, "half"),
                Event.TurnDone(turn, StopReason.Error),
            )

        assertEquals(listOf(user("hi")), History.of(events).messages)
    }

    private companion object {
        const val MAX_TOKENS = 1024
        const val STABLE_BLOCKS = 3
        const val SYSTEM_BLOCKS = 4
        const val MAX_MARKS = 3
        const val MANY_MESSAGES = 32
        const val LONG_RESULT = 4000
        const val CACHED = 77
        val PNG = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47)
        val JPEG = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte())
        val NOT_UTF8 = byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0x00)
    }
}
