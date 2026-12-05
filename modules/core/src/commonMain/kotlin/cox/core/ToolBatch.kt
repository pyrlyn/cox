package cox.core

import cox.protocol.ArchivePut
import cox.protocol.ArchiveRef
import cox.protocol.CallId
import cox.protocol.Concurrency
import cox.protocol.Event
import cox.protocol.HookEvent
import cox.protocol.HookOutcome
import cox.protocol.ItemId
import cox.protocol.ItemKind
import cox.protocol.Risk
import cox.protocol.StoreException
import cox.protocol.Tool
import cox.protocol.ToolCall
import cox.protocol.ToolCx
import cox.protocol.ToolError
import cox.protocol.ToolException
import cox.protocol.ToolOutput
import cox.protocol.ToolResult
import cox.protocol.TurnId
import cox.protocol.Workspace
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * The tool calls of one answer. Every call is announced, then each goes through the gate in turn, then the ones
 * that passed run, and only when all of them are over are the results recorded, in the order the model asked:
 * a provider wants the results of one answer together.
 */
internal class ToolBatch(
    private val live: Live,
    private val turn: TurnId,
    private val interrupt: Deferred<Unit>,
) {
    private val checkpoints = Checkpoints(live)
    private val setup = live.setup
    private val tools = setup.tools.associateBy { it.spec.name }
    private val hooks = HookSite(live)

    suspend fun run(requested: List<Requested>) {
        val calls = requested.map(::rated)
        announce(requested, calls)
        val results = HashMap<CallId, ToolResult>()
        val cleared = ArrayList<Cleared>()
        val gate = Gate(live, interrupt)
        for (asked in calls) {
            val tool = tools[asked.name]
            val call = tool?.let { hooked(it, asked) }
            when {
                tool == null -> {
                    results[asked.id] = failed("unknown tool ${asked.name}")
                }

                call is Hooked.Blocked -> {
                    results[asked.id] = failed("blocked by hook: ${call.reason}")
                }

                call is Hooked.Judge -> {
                    when (val gated = gate.pass(tool, call.call)) {
                        is Gated.Run -> cleared += Cleared(tool, gated.call)
                        is Gated.Refused -> results[asked.id] = failed("permission denied: ${gated.reason}")
                    }
                }
            }
        }
        results += execute(cleared)
        val done = calls.map { it.id to (results[it.id] ?: failed("tool did not return")) }
        done.forEach { (id, result) -> live.emit(Event.ToolCallDone(id, result)) }
        // Tool results are text the user will search for.
        live.index(done.joinToString("\n") { it.second.visible })
    }

    // `PreToolUse` runs before the permission engine, so a rewritten input is what the rules judge.
    private suspend fun hooked(
        tool: Tool,
        call: ToolCall,
    ): Hooked {
        val asked =
            buildJsonObject {
                put(TOOL_NAME, call.name)
                put(TOOL_INPUT, call.input)
            }
        return when (val outcome = hooks.fire(HookEvent.PRE_TOOL_USE, asked)) {
            is HookOutcome.Block -> {
                Hooked.Blocked(outcome.reason)
            }

            is HookOutcome.Modify -> {
                Hooked.Judge(HookSite.toolInput(outcome.input)?.let { rerated(tool, call, it) } ?: call)
            }

            else -> {
                Hooked.Judge(call)
            }
        }
    }

    // A new input is a new call as far as the rules go: risk, subject and segments change with it.
    private fun rerated(
        tool: Tool,
        call: ToolCall,
        input: JsonElement,
    ): ToolCall =
        call.copy(
            input = input,
            risk = tool.risk(input),
            subject = tool.subject(input),
            segments = tool.segments(input),
        )

    // Informational: the verdict is not applied.
    private suspend fun posted(
        call: ToolCall,
        output: ToolOutput,
    ) {
        val event = if (output.isError) HookEvent.POST_TOOL_USE_FAILURE else HookEvent.POST_TOOL_USE
        val done =
            buildJsonObject {
                put(TOOL_NAME, call.name)
                put(TOOL_INPUT, call.input)
                put(
                    "tool_response",
                    buildJsonObject {
                        put("text", output.text)
                        put("is_error", output.isError)
                    },
                )
            }
        hooks.fire(event, done)
    }

    private sealed interface Hooked {
        class Judge(
            val call: ToolCall,
        ) : Hooked

        class Blocked(
            val reason: String,
        ) : Hooked
    }

    // What a call is to the permission decision. An unknown tool has nothing to judge and fails on its own.
    private fun rated(requested: Requested): ToolCall {
        val tool = tools[requested.name]
        return ToolCall(
            id = requested.id,
            name = requested.name,
            input = requested.input,
            // By call, not by tool: a tool may rate one input as more dangerous than another.
            risk = tool?.risk(requested.input) ?: Risk.READ_ONLY,
            subject = tool?.subject(requested.input).orEmpty(),
            segments = tool?.segments(requested.input),
        )
    }

    // A signed call is preceded by an empty signed thinking item, so the fold puts the block back in front of
    // the call it was streamed with.
    private suspend fun announce(
        requested: List<Requested>,
        calls: List<ToolCall>,
    ) {
        requested.zip(calls).forEach { (asked, call) ->
            if (asked.signature != null) {
                val item = ItemId.new()
                live.emit(Event.ItemStarted(item, ItemKind.Thinking(text = "", signature = asked.signature)))
                live.emit(Event.ItemDone(item))
            }
            live.emit(Event.ToolCallRequested(call))
        }
    }

    // Exclusive tools, and writers that cannot say which paths they change, run alone and first, in the order
    // asked. The rest run side by side, except that calls on one path keep their order.
    private suspend fun execute(cleared: List<Cleared>): Map<CallId, ToolResult> {
        val (serial, parallel) = cleared.partition { it.alone() }
        val results = HashMap<CallId, ToolResult>()
        for (one in serial) results[one.call.id] = runOne(one)
        val groups = Schedule.groupByPath(parallel.map { paths(it) to it })
        val limit = Semaphore(maxOf(1, setup.config.core.parallelTools))
        coroutineScope {
            groups
                .map { group -> async { limit.withPermit { group.map { it.call.id to runOne(it) } } } }
                .awaitAll()
        }.flatten().forEach { (id, result) -> results[id] = result }
        return results
    }

    // Read-only calls are never asked for paths: they cannot collide.
    private fun paths(one: Cleared): List<String> =
        if (one.call.risk == Risk.READ_ONLY) {
            emptyList()
        } else {
            one.tool
                .touches(one.call.input)
                .orEmpty()
                .map { Schedule.lexicalPath(setup.cwd, it) }
        }

    private suspend fun runOne(one: Cleared): ToolResult {
        val started = setup.timeSource.markNow()
        val call = one.call
        val cx =
            ToolCx(
                session = live.id,
                call = call.id,
                workspace = workspace(),
                archive = setup.archive,
                output = { live.emit(Event.ToolCallOutput(call.id, it)) },
                relay = Questions(live),
            )
        val pending = checkpoints.before(turn, one.tool, call)
        val output =
            interruptible(interrupt) { invoke(one.tool, call, cx) } ?: errorOutput(ToolError.Cancelled.describe())
        checkpoints.after(turn, call.id, pending)
        posted(call, output)
        // The whole output is archived before anything else reads it, so no later step can lose a byte of it.
        val bytes = output.text.encodeToByteArray()
        val archived =
            try {
                setup.archive.put(ArchivePut(live.id, call.id, one.tool.spec.name, subject = null, bytes = bytes))
            } catch (_: StoreException) {
                null
            }
        return ToolResult(
            ok = !output.isError,
            visible = if (archived == null) NOT_ARCHIVED else output.text,
            archive = archived?.let { ArchiveRef(it, bytes.size.toLong()) },
            bytes = bytes.size.toLong(),
            durationMs = started.elapsedNow().inWholeMilliseconds,
            diff = output.diff,
            structured = output.structured,
        )
    }

    // A tool that fails in a way it did not declare is a broken extension, not a broken session: the model reads
    // what happened and the turn goes on.
    @Suppress("TooGenericExceptionCaught")
    private suspend fun invoke(
        tool: Tool,
        call: ToolCall,
        cx: ToolCx,
    ): ToolOutput =
        try {
            tool.call(call.input, cx)
        } catch (failure: ToolException) {
            errorOutput(failure.error.describe())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            errorOutput("tool ${call.name} failed: ${failure.message ?: failure::class.simpleName}")
        }

    private fun workspace(): Workspace =
        Workspace(
            cwd = setup.cwd,
            roots = live.roots,
            sandbox = setup.config.sandbox.policy(),
        )

    private fun errorOutput(text: String): ToolOutput = ToolOutput(text = text, isError = true)

    private fun failed(message: String): ToolResult =
        ToolResult(
            ok = false,
            visible = message,
            archive = null,
            bytes = message.encodeToByteArray().size.toLong(),
            durationMs = 0,
            diff = null,
            structured = null,
        )

    private class Cleared(
        val tool: Tool,
        val call: ToolCall,
    ) {
        fun alone(): Boolean =
            tool.spec.concurrency == Concurrency.EXCLUSIVE ||
                (call.risk != Risk.READ_ONLY && tool.touches(call.input) == null)
    }

    private companion object {
        const val NOT_ARCHIVED = "tool output could not be archived"
        const val TOOL_NAME = "tool_name"
        const val TOOL_INPUT = "tool_input"
    }
}
