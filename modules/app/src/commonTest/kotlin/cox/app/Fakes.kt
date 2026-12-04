package cox.app

import cox.protocol.ArchiveId
import cox.protocol.SessionId
import kotlinx.coroutines.channels.Channel
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive

/** The intent text that makes [FakeLive.send] fork a child session. */
internal const val FORK = "fork"

internal val testHost = HostInfo(WIRE_VERSION, "0.1.2", "linux", "aarch64", "bwrap")

/**
 * A session whose "timeline" is the texts it was sent, one block each. It folds whether or not a pump pulls, and a
 * snapshot takes in what was queued, as the archive's controller does for a reattaching client.
 */
internal class FakeLive(
    override val id: SessionId = SessionId.new(),
) : LiveSession {
    private val blocks = mutableListOf<JsonElement>()
    private val queued = Channel<List<JsonElement>>(Channel.UNLIMITED)

    var ended = false
        private set

    override val warnings: List<String> = listOf("line one\nline two")

    override val plugins: PluginSurface = NoPlugins

    override fun snapshot(): List<JsonElement> {
        while (queued.tryReceive().isSuccess) continue
        return blocks.toList()
    }

    override suspend fun nextPatches(): List<JsonElement>? = queued.receiveCatching().getOrNull()

    override suspend fun send(intent: JsonElement): LiveSession? {
        val text = intent.jsonPrimitive.content
        val block = JsonPrimitive(text)
        blocks += block
        queued.send(listOf(block))
        return if (text == FORK) FakeLive() else null
    }

    override suspend fun output(archive: ArchiveId): String = "out\n"

    override fun complete(
        token: String,
        limit: Int,
    ): List<JsonElement> = emptyList()

    override suspend fun changes(): JsonElement = JsonObject(emptyMap())

    override fun plan(): List<JsonElement> = emptyList()

    override fun end() {
        ended = true
        queued.close()
    }
}

/** An app whose workspace is empty and whose sessions are [FakeLive]s, each remembered in [opened]. */
internal class FakeApp : AppCore {
    val opened = mutableListOf<FakeLive>()

    override val info: HostInfo = testHost

    override suspend fun projects(limit: Long): List<Project> = emptyList()

    override suspend fun sessions(
        project: String,
        limit: Long,
    ): List<SessionEntry> = emptyList()

    override suspend fun search(
        query: String,
        limit: Long,
    ): List<SearchHit> = emptyList()

    override suspend fun open(
        cwd: String,
        resume: SessionId?,
        theme: String,
    ): LiveSession = FakeLive(resume ?: SessionId.new()).also { opened += it }

    override fun inbox(): List<JsonElement> = listOf(JsonPrimitive("waiting"))
}
