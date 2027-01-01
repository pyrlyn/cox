package cox.core

import cox.protocol.ArchivePut
import cox.protocol.ArchiveRef
import cox.protocol.CallId
import cox.protocol.Concurrency
import cox.protocol.Event
import cox.protocol.ItemId
import cox.protocol.ItemKind
import cox.protocol.ModelId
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

/**
 * The tool calls of one answer. Every call is announced, then each goes through the gate in turn, then the ones
 * that passed run, and only when all of them are over are the results recorded, in the order the model asked:
 * a provider wants the results of one answer together.
 */
internal class ToolBatch(
    private val live: Live,
    private val turn: TurnId,
    private val interrupt: Deferred<Unit>,
    private val images: ToolImages,
    // The model that reads the results.
    private val model: ModelId?,
    // Who asked for the calls when it is not the model; the approval names it.
    private val origin: String? = null,
) {
    private val checkpoints = Checkpoints(live)
    private val setup = live.setup
    private val tools = setup.tools.map { (it as? AgentTool)?.of(live) ?: it }.associateBy { it.spec.name }
    private val hooks = ToolHooks(live)

    /**
     * Runs [requested] and answers each call's result, in the order asked. An image the model cannot have is only
     * left out of what is recorded.
     */
    suspend fun run(requested: List<Requested>): List<Pair<CallId, ToolResult>> {
        val calls = requested.map(::rated)
        announce(requested, calls)
        val results = HashMap<CallId, ToolResult>()
        val cleared = ArrayList<Cleared>()
        // Every `PreToolUse` of the batch runs before its first approval, so the batch's one `risk` question sees the
        // inputs the engine will judge.
        val hooked = ArrayList<Pair<Tool, ToolCall>>()
        for (asked in calls) {
            val tool = tools[asked.name]
            val call = tool?.let { hooks.pre(it, asked) }
            when {
                tool == null -> results[asked.id] = failed("unknown tool ${asked.name}")
                call is ToolHooks.Hooked.Blocked -> results[asked.id] = failed("blocked by hook: ${call.reason}")
                call is ToolHooks.Hooked.Judge -> hooked += tool to call.call
            }
        }
        // `risk` advice may only raise what the engine judges next.
        val advised = Advise(live).risk(hooked.map { it.second })
        val gate = Gate(live, interrupt, origin)
        for ((tool, call) in hooked.map { it.first }.zip(advised)) {
            when (val gated = gate.pass(tool, call)) {
                is Gated.Run -> cleared += Cleared(tool, gated.call)
                is Gated.Refused -> results[call.id] = failed("permission denied: ${gated.reason}")
            }
        }
        val outputs = execute(cleared)
        // A plugin asked for the output itself; the limits are for what the model reads.
        results += if (origin == null) Shown(live).shape(cleared.map { it.call }, outputs) else outputs
        val done = calls.map { it.id to (results[it.id] ?: failed("tool did not return")) }
        val known = live.read { foundTools }
        done.forEach { (id, result) -> live.emit(Event.ToolCallDone(id, images.admit(result, model))) }
        val added = live.read { foundTools } - known.toSet()
        if (added.isNotEmpty()) live.emit(FoundTools.notice(added))
        // Tool results are text the user will search for.
        live.index(done.joinToString("\n") { it.second.visible })
        return done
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
        hooks.post(call, output)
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
    }
}
