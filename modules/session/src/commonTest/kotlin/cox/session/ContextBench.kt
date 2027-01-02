package cox.session

import cox.core.MemoryStore
import cox.core.Session
import cox.core.SessionSetup
import cox.protocol.Concurrency
import cox.protocol.Config
import cox.protocol.Content
import cox.protocol.ContextConfig
import cox.protocol.CoreConfig
import cox.protocol.CoxJson
import cox.protocol.Job
import cox.protocol.Provider
import cox.protocol.ProviderEvent
import cox.protocol.ProviderModel
import cox.protocol.ProviderSection
import cox.protocol.Providers
import cox.protocol.RepoMapper
import cox.protocol.Request
import cox.protocol.Risk
import cox.protocol.Submission
import cox.protocol.Tier
import cox.protocol.Tool
import cox.protocol.ToolCx
import cox.protocol.ToolOutput
import cox.protocol.ToolSpec
import cox.protocol.strField
import cox.protocol.stringOrNull
import cox.provider.testkit.Scenario
import cox.provider.testkit.Scripted
import cox.provider.testkit.ToolCallSpec
import cox.provider.testkit.TurnSpec
import cox.sandbox.testkit.FakeTree
import cox.tokens.estimate
import kotlinx.coroutines.channels.consumeEach
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import kotlin.math.roundToLong

private const val WORK = "/work"
private const val SESSIONS = "sessions/"
private const val WORKSPACE = "workspace/"

/** One user turn of a written session: what the model says and calls, and how it ends. */
internal class BenchTurn(
    val user: String,
    val assistant: String,
    val calls: List<ToolCallSpec>,
    val answer: String,
)

/** A written session, and the summary a model could have given of it. */
internal class BenchSession(
    val turns: List<BenchTurn>,
    val summary: String,
) {
    operator fun plus(next: BenchSession): BenchSession =
        BenchSession(turns + next.turns, "$summary\n\n${next.summary}")

    companion object {
        /** Reads a session of the archive: a line with the summary, then one per turn. */
        fun parse(text: String): BenchSession {
            val lines = text.trim().lines().map(CoxJson::parseToJsonElement)
            return BenchSession(lines.drop(1).map(::turn), lines.first().strField("summary"))
        }

        private fun turn(line: JsonElement): BenchTurn {
            val calls = line.jsonObject.getValue("calls").jsonArray
            return BenchTurn(
                user = line.strField("user"),
                assistant = line.strField("assistant"),
                calls = calls.map { ToolCallSpec(it.strField("tool"), it.jsonObject.getValue("input")) },
                answer = line.strField("final"),
            )
        }

        /** The archive's five, and one whose tool answers in JSON. */
        fun all(): List<BenchSession> =
            TokenFixtures.files
                .filterKeys { it.startsWith(SESSIONS) }
                .values
                .map(::parse) + DesignNodes.session()
    }
}

/** What a replay leaves out. By default nothing is: every mechanism is on, as cox ships it. */
internal data class BenchVariant(
    val context: ContextConfig = ContextConfig(),
    val outlines: Boolean = true,
    val deferred: Boolean = true,
    val foldsJson: Boolean = true,
    /** The window of the model; without one the conversation is never compacted. */
    val window: Int? = null,
)

/**
 * What the requests of a replay hold. [input] is every token sent, by cox's own estimate. [priced] is the same in
 * tokens at the full input price, for a provider that keeps the whole prefix cached from one call to the next.
 */
internal data class BenchCost(
    val input: Long,
    val priced: Long,
    val largest: Int,
    val calls: Int,
) {
    operator fun plus(other: BenchCost): BenchCost =
        BenchCost(input + other.input, priced + other.priced, maxOf(largest, other.largest), calls + other.calls)

    companion object {
        // Anthropic's price of a token written to the cache and of one read from it, in input tokens.
        private const val CACHE_WRITE = 1.25
        private const val CACHE_READ = 0.1

        fun of(requests: List<Request>): BenchCost {
            val sizes = requests.map { estimate(it).tokens }
            // A summary is asked for in a request of its own, which shares no prefix with the conversation.
            val main = requests.filter { it.job == Job.Main }
            val read = main.zipWithNext(::shared).sum()
            val input = sizes.sumOf { it.toLong() }
            val priced = ((input - read) * CACHE_WRITE + read * CACHE_READ).roundToLong()
            return BenchCost(input, priced, sizes.max(), requests.size)
        }

        /** How many tokens of [next] are the start of [before] as well. */
        private fun shared(
            before: Request,
            next: Request,
        ): Long {
            if (before.system != next.system || before.tools != next.tools) return 0
            val same = before.messages.zip(next.messages).takeWhile { (old, new) -> old == new }
            return estimate(next.copy(messages = next.messages.take(same.size))).tokens.toLong()
        }
    }
}

/**
 * Replays written sessions through the real loop with the real tools, and weighs the requests it makes. The model is a
 * script, so nothing here says how well one works with what it is shown, or how often it would ask for the rest.
 */
internal class ContextBench(
    private val tools: List<Tool>,
    private val repoMapper: RepoMapper?,
) {
    /** Each of [sessions] in a session of its own. */
    suspend fun replayEach(
        sessions: List<BenchSession>,
        variant: BenchVariant = BenchVariant(),
    ): BenchCost = sessions.map { replay(it, variant) }.reduce(BenchCost::plus)

    suspend fun replay(
        session: BenchSession,
        variant: BenchVariant = BenchVariant(),
    ): BenchCost {
        val recorder = Recorder(Scripted(Scenario(script(session, variant))))
        val store = MemoryStore()
        val offered = (tools + DesignNodes(variant.foldsJson)).map { if (variant.deferred) it else Undeferred(it) }
        val setup = SessionSetup(config(variant), recorder, offered, store, store, WORK, repoMapper = repoMapper)
        val opened = Session.open(setup)
        coroutineScope {
            // The channel is bounded: a session whose events nobody reads stands still.
            val reader = launch { opened.events.consumeEach {} }
            session.turns.forEach { opened.submit(Submission.UserTurn(it.user, emptyList(), confirmThink = false)) }
            reader.cancel()
        }
        val main = recorder.requests.count { it.job == Job.Main }
        check(main == 2 * session.turns.size) { "$main provider calls for ${session.turns.size} turns" }
        val results = recorder.requests.flatMap { it.messages }.flatMap { it.content }
        check(results.none { it is Content.ToolResult && it.isError }) { "a tool failed, so its result is not weighed" }
        return BenchCost.of(recorder.requests)
    }

    private fun script(
        session: BenchSession,
        variant: BenchVariant,
    ): List<TurnSpec> =
        session.turns.flatMap { turn ->
            val calls = turn.calls.map { if (variant.outlines) it else it.copy(input = whole(it.input)) }
            listOf(
                TurnSpec(turn.assistant, calls, job = Job.Main),
                TurnSpec(turn.answer, job = Job.Main),
                // Left over unless the conversation is compacted.
                TurnSpec(session.summary, job = Job.Compact),
            )
        }

    private fun whole(input: JsonElement): JsonElement = JsonObject(input.jsonObject - "mode")

    private fun config(variant: BenchVariant): Config {
        val config = Config(core = CoreConfig(workspaceRoots = listOf(WORK)), context = variant.context)
        val window = variant.window ?: return config
        val model = ProviderModel(config.tiers[Tier.CODE].model, contextWindow = window)
        val section = ProviderSection(models = listOf(model))
        return config.copy(providers = Providers(sections = mapOf(Providers.ANTHROPIC to section)))
    }

    private class Recorder(
        private val inner: Provider,
    ) : Provider by inner {
        val requests = ArrayList<Request>()

        override fun stream(request: Request): Flow<ProviderEvent> {
            requests += request
            return inner.stream(request)
        }
    }

    private class Undeferred(
        private val inner: Tool,
    ) : Tool by inner {
        override val spec: ToolSpec = inner.spec.copy(deferred = false)
    }

    companion object {
        /** The workspace the written sessions are about. */
        fun workspace(): FakeTree =
            TokenFixtures.files
                .filterKeys { it.startsWith(WORKSPACE) }
                .entries
                .fold(FakeTree().dir(WORK)) { tree, (path, text) ->
                    tree.file("$WORK/${path.removePrefix(WORKSPACE)}", text)
                }

        /** A repository whose map fills any budget of the bench; the one the sessions are about has seven files. */
        fun repository(): FakeTree =
            (1..MODULES).fold(FakeTree().dir(WORK)) { tree, number ->
                tree.file("$WORK/src/module$number.rs", "pub fn open$number() {}\npub fn close$number() {}\n")
            }

        private const val MODULES = 500
    }
}

/** A tool as a design app's MCP server might offer it: the nodes of a page as JSON on one line. */
internal class DesignNodes(
    private val isJson: Boolean,
) : Tool {
    override val spec: ToolSpec =
        ToolSpec(
            name = NAME,
            description = "The nodes of one page of the open design, as JSON.",
            inputSchema =
                buildJsonObject {
                    put("type", "object")
                    putJsonObject("properties") { putJsonObject(PAGE) { put("type", "string") } }
                },
            deferred = false,
            risk = Risk.READ_ONLY,
            concurrency = Concurrency.PARALLEL,
        )

    override fun subject(input: JsonElement): String = input.stringOrNull(PAGE).orEmpty()

    // One more byte makes it no JSON, and nothing folds it.
    override suspend fun call(
        input: JsonElement,
        cx: ToolCx,
    ): ToolOutput = ToolOutput(page(subject(input)) + if (isJson) "" else ";", isError = false)

    companion object {
        private const val NAME = "design_nodes"
        private const val PAGE = "page"
        private const val CARDS = 24
        private const val ROW_HEIGHT = 88
        private const val TITLE = """{"family":"Inter","weight":600,"size":16,"line_height":24}"""
        private const val BODY = """{"family":"Inter","weight":400,"size":14,"line_height":20}"""
        private const val INK = """[{"type":"SOLID","color":{"r":0.07,"g":0.07,"b":0.09,"a":1}}]"""
        private const val PAPER = """[{"type":"SOLID","color":{"r":1,"g":1,"b":1,"a":1}}]"""

        /** A list of cards, each with a title and a text: styles repeat, ids, names and places do not. */
        fun page(name: String): String =
            (1..CARDS).joinToString(",", """{"type":"PAGE","name":"$name","children":[""", "]}") { card(name, it) }

        private fun card(
            page: String,
            index: Int,
        ): String =
            """{"id":"$page:$index","name":"Card $index","type":"FRAME","fills":$PAPER,"radius":12,""" +
                """"bounds":{"x":24,"y":${index * ROW_HEIGHT},"width":342,"height":80},"children":[""" +
                text("$page:$index:1", "Title", "Item $index of $page", TITLE) + "," +
                text("$page:$index:2", "Text", "What item $index is about", BODY) + "]}"

        private fun text(
            id: String,
            name: String,
            characters: String,
            style: String,
        ): String =
            """{"id":"$id","name":"$name","type":"TEXT","characters":"$characters","fills":$INK,"style":$style}"""

        fun session(): BenchSession {
            val pages = listOf("home", "search", "cart", "orders", "profile", "help")
            val turns =
                pages.map { page ->
                    val call = ToolCallSpec(NAME, buildJsonObject { put(PAGE, page) })
                    BenchTurn("What is on the $page page?", "Looking at it.", listOf(call), "A list of cards.")
                }
            return BenchSession(turns, "## Goal\nList what each page shows\n## Next step\nCompare the card styles")
        }
    }
}
