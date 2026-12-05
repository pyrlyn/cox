@file:OptIn(ExperimentalAtomicApi::class)

package cox.cli

import cox.protocol.Event
import cox.protocol.Job
import cox.protocol.SessionId
import cox.protocol.UsageRow
import cox.store.SqliteStore
import cox.store.usageForSession
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.readString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import loopback.LoopbackServer
import platform.posix.usleep
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.test.assertEquals

// What Jev's end-to-end tests share (the archive's `plugins_jev.rs` rig): a server standing in for api.typesafe.ai and
// a scratch home with the committed jev package installed and granted.

internal const val JEV_KEY = "jev-e2e-key-do-not-leak"
internal const val JEV_TABLE_KEY = "jev-table-key-do-not-leak"

/** One request the stand-in for api.typesafe.ai received. */
internal class Received(
    raw: String,
) {
    private val head = raw.substringBefore("\r\n\r\n")

    val body: String = raw.substringAfter("\r\n\r\n", "")

    val line: String = head.lineSequence().first()

    /** Every value of header [name], in the order sent. */
    fun header(name: String): List<String> =
        head
            .lines()
            .drop(1)
            .filter { it.substringBefore(':').trim().equals(name, ignoreCase = true) }
            .map { it.substringAfter(':').trim() }

    fun json(): JsonObject = Json.parseToJsonElement(body).jsonObject
}

/** A server on 127.0.0.1 that answers every request with [status] and [body], after [delayMs]; it keeps each one. */
internal class Typesafe(
    status: String,
    body: String,
    delayMs: Int = 0,
) : AutoCloseable {
    private val seen = AtomicReference(emptyList<String>())
    private val server =
        LoopbackServer { request ->
            keep(request.decodeToString())
            if (delayMs > 0) usleep((delayMs * MICROS).toUInt())
            val bytes = body.encodeToByteArray().size
            (
                "HTTP/1.1 $status\r\nContent-Type: application/json\r\nContent-Length: $bytes\r\n" +
                    "Connection: close\r\n\r\n$body"
            ).encodeToByteArray()
        }

    val url: String get() = server.url

    val requests: List<Received> get() = seen.load().map(::Received)

    private fun keep(request: String) {
        while (true) {
            val before = seen.load()
            if (seen.compareAndSet(before, before + request)) return
        }
    }

    override fun close() = server.close()

    companion object {
        private const val MICROS = 1_000

        /** A System One reply to a batch of [items] calls: each `high` on every risk question, or low on all four. */
        fun risk(
            items: Int,
            high: Boolean,
            inputTokens: Long,
            delayMs: Int = 0,
        ): Typesafe {
            val (severity, p) = if (high) 2.8 to 0.9 else 0.4 to 0.05
            val answers =
                buildJsonObject {
                    for (i in 0 until items) {
                        putJsonObject("$i.severity") {
                            put("type", "score")
                            put("score", severity)
                            put("confidence", 0.9)
                            putJsonObject("legend") { put("0", "only reads") }
                            putJsonObject("probabilities") { put("0", 0.9) }
                        }
                        for (name in listOf("irreversible", "external_effect", "exfiltration")) {
                            putJsonObject("$i.$name") {
                                put("type", "noul")
                                put("noul", p)
                            }
                        }
                    }
                }
            return Typesafe("200 OK", reply(answers, inputTokens).toString(), delayMs)
        }

        /** A System One reply to the `route` questions: `tier` is [choice] at [confidence], `wants_depth` [depth]. */
        fun route(
            choice: String,
            confidence: Double,
            depth: Double,
        ): Typesafe {
            val answers =
                buildJsonObject {
                    putJsonObject("tier") {
                        put("type", "choice")
                        put("choice", choice)
                        put("confidence", confidence)
                        putJsonObject("probabilities") {
                            put("cheap", confidence)
                            put("code", 1.0 - confidence)
                            put("other", 0.0)
                        }
                    }
                    putJsonObject("wants_depth") {
                        put("type", "noul")
                        put("noul", depth)
                    }
                }
            return Typesafe("200 OK", reply(answers, inputTokens = 20).toString())
        }

        private fun reply(
            answers: JsonObject,
            inputTokens: Long,
        ): JsonObject =
            buildJsonObject {
                put("model", "jev-1.13.0")
                put("answers", answers)
                putJsonObject("usage") {
                    put("input_tokens", inputTokens)
                    put("output_tokens", 0)
                }
            }
    }
}

/**
 * A scratch home with the jev fixture installed and granted, and a scripted run: [turns] before a closing turn,
 * [table] extra `[providers.typesafe]` lines, [decide] the `[plugins.decide]` lines and [permissions] extra lines after
 * `mode = "auto"`.
 */
internal class JevRig(
    root: Path,
    server: Typesafe,
    turns: String,
    table: String = "",
    decide: String = RISK,
    permissions: String = "",
) {
    val scratch = Scratch(root)
    private val scenario = Path(scratch.home, "scenario.toml")

    init {
        scratch.write(scenario, "$turns[[turn]]\ntext = \"done\"\n")
        scratch.write(
            Path(scratch.home, "config.toml"),
            "[providers.typesafe]\nbase_url = \"${server.url}\"\n$table\n[plugins.decide]\n$decide\n" +
                "[permissions]\nmode = \"auto\"\n$permissions",
        )
        assertEquals(EXIT_OK, scratch.plugin("install", pluginFixture("jev"), "--yes").exit)
    }

    private val environment =
        mapOf(
            "COX_PROVIDER" to "scripted",
            "COX_SCENARIO" to scenario.toString(),
            "TYPESAFE_API_KEY" to JEV_KEY,
            "JEV_TABLE_KEY" to JEV_TABLE_KEY,
        )

    /** One headless turn; a budget stop may end it unsuccessfully, which a test may mean to see. */
    fun run(vararg extra: String): Ran =
        scratch.cox(
            listOf("--cwd", scratch.cwd.toString(), "run", "-p", "write them", "--output-format", "json") + extra,
            environment,
            realTime = true,
        )

    /** Every event of every session in this home. */
    fun events(): List<Event> = stored { store, ids -> ids.flatMap { store.rolloutRead(it).events } }

    /** The rollout as the text a key could leak into. */
    fun rolloutText(): String =
        sessions().joinToString("\n") {
            SystemFileSystem.source(Path(scratch.home, "sessions", "${it.value}.jsonl")).buffered().use { source ->
                source.readString()
            }
        }

    /** The notices the jev plugin queued. */
    fun notices(): List<String> =
        events().filterIsInstance<Event.Notice>().map { it.text }.filter { it.startsWith("plugin jev: ") }

    fun rows(): List<UsageRow> = stored { store, ids -> ids.flatMap { store.usageForSession(it) } }

    fun jevRows(): List<UsageRow> = rows().filter { it.job == Job.Plugin("jev") }

    fun wrote(file: String): Boolean = SystemFileSystem.exists(Path(scratch.cwd, file))

    private fun sessions(): List<SessionId> =
        SystemFileSystem
            .list(Path(scratch.home, "sessions"))
            .map { it.name.substringBefore('.') }
            .distinct()
            .sorted()
            .map(::SessionId)

    private fun <T> stored(read: suspend (SqliteStore, List<SessionId>) -> T): T =
        runBlockingTest {
            val store = SqliteStore.open(scratch.home)
            try {
                read(store, sessions())
            } finally {
                store.close()
            }
        }

    companion object {
        /** Jev as the `risk` advisor, with time to answer. */
        const val RISK = "risk = \"jev\"\nrisk_ms = 30000\n"

        /** Jev as the `route` advisor, with time to answer. */
        const val ROUTE = "route = \"jev\"\nroute_ms = 30000\n"

        /** One turn per file, each writing it: each write is one tool batch and one `risk` question. */
        fun writes(vararg files: String): String = files.joinToString("") { batch(it) }

        /** One turn whose tool batch writes every one of [files]. */
        fun batch(vararg files: String): String =
            "[[turn]]\ntext = \"writing\"\ntool_calls = [" + files.joinToString(", ", transform = ::write) + "]\n\n"

        private fun write(file: String) = "{ name = \"write\", input = { path = \"$file\", content = \"x\" } }"
    }
}
