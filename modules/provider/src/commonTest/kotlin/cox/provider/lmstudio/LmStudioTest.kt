package cox.provider.lmstudio

import cox.protocol.CoxJson
import cox.protocol.ProviderError
import cox.protocol.ProviderException
import cox.protocol.Transport
import cox.provider.HttpCall
import cox.provider.testkit.FakeReply
import cox.provider.testkit.FakeTransport
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LmStudioTest {
    private val fixture = LmStudioFixtures.files.getValue("models.json")

    // The live capture with [change] applied to the instances of every model.
    private fun withInstances(change: (JsonArray) -> JsonElement): String {
        val models =
            CoxJson.parseToJsonElement(fixture).jsonObject.getValue("models").jsonArray.map { model ->
                val fields = model.jsonObject
                JsonObject(fields + ("loaded_instances" to change(fields.getValue("loaded_instances").jsonArray)))
            }
        return JsonObject(mapOf("models" to JsonArray(models))).toString()
    }

    private val unloaded = withInstances { JsonArray(emptyList()) }

    private fun client(
        http: FakeTransport,
        key: String? = null,
    ) = LmStudio(Transport("http://localhost:1234/", apiKeyEnv = "", timeoutS = TIMEOUT_S, maxRetries = 0), key, http)

    @Test
    fun theLiveCaptureReadsItsLoadedContextAndCapabilities() {
        val list = CoxJson.decodeFromString(ModelList.serializer(), fixture)
        val model = list.find(MODEL)
        val embedding = list.find("text-embedding-nomic-embed-text-v1.5")

        assertEquals(LOADED_CONTEXT to MAX_CONTEXT, model?.loadedContext() to model?.maxContextLength)
        assertEquals(true, model?.toolUse())
        assertEquals(listOf("off", "on"), model?.capabilities?.reasoning?.allowedOptions)
        assertEquals(emptyList(), model?.warnings())
        // An embedding model has no capabilities: not a tool-use model, and here not loaded either.
        assertNull(embedding?.loadedContext())
        assertEquals(2, embedding?.warnings()?.size)
    }

    @Test
    fun aLoadedModelIsReadWithoutLoadingIt() =
        runTest {
            val http = FakeTransport(FakeReply.body(fixture))

            val model = client(http, key = "lm-test").prepare(MODEL, load = true, contextLength = ASKED_CONTEXT)

            val call = http.calls.single()
            assertEquals(LOADED_CONTEXT, model.loadedContext())
            assertEquals(HttpCall.GET to "http://localhost:1234/api/v1/models", call.method to call.url)
            assertEquals(listOf("authorization" to "Bearer lm-test"), call.headers.map { it.name to it.value })
            assertTrue(call.headers.single().sensitive)
            assertEquals(TIMEOUT_S, call.timeoutS)
        }

    @Test
    fun anUnloadedModelIsLeftAloneWhenLoadIsOff() =
        runTest {
            val http = FakeTransport(FakeReply.body(unloaded))

            val model = client(http).prepare(MODEL, load = false, contextLength = null)

            assertNull(model.loadedContext())
            assertEquals(1, http.calls.size)
            assertEquals(emptyList(), http.calls.single().headers)
        }

    @Test
    fun aLoadAsksForTheConfiguredContextAndReadsBackWhatWasAllocated() =
        runTest {
            val after =
                withInstances { instances ->
                    JsonArray(
                        instances.map {
                            val config = buildJsonObject { put("context_length", ASKED_CONTEXT) }
                            JsonObject(it.jsonObject + ("config" to config))
                        },
                    )
                }
            val loaded =
                """{"type":"llm","instance_id":"$MODEL","load_time_seconds":9.1,"status":"loaded",
                    "load_config":{"context_length":$ASKED_CONTEXT}}"""
            val http = FakeTransport(FakeReply.body(unloaded), FakeReply.body(loaded), FakeReply.body(after))

            val model = client(http).prepare(MODEL, load = true, contextLength = ASKED_CONTEXT)

            val load = http.calls[1]
            assertEquals(ASKED_CONTEXT, model.loadedContext())
            assertEquals(HttpCall.POST to "http://localhost:1234/api/v1/models/load", load.method to load.url)
            assertEquals(
                buildJsonObject {
                    put("model", MODEL)
                    put("context_length", ASKED_CONTEXT)
                    put("echo_load_config", true)
                },
                CoxJson.parseToJsonElement(load.body.orEmpty()),
            )
        }

    @Test
    fun theEchoedConfigStandsInWhileTheListDoesNotShowTheInstanceYet() =
        runTest {
            val loaded = """{"instance_id":"i-1","status":"loaded","load_config":{"context_length":$ASKED_CONTEXT}}"""
            val http = FakeTransport(FakeReply.body(unloaded), FakeReply.body(loaded), FakeReply.body(unloaded))

            val model = client(http).prepare(MODEL, load = true, contextLength = null)

            assertEquals(listOf(LoadedInstance("i-1", InstanceConfig(ASKED_CONTEXT))), model.loadedInstances)
            // No context length was configured, so none is sent and the server picks its default.
            assertEquals(
                setOf("model", "echo_load_config"),
                CoxJson
                    .parseToJsonElement(http.calls[1].body.orEmpty())
                    .jsonObject.keys,
            )
        }

    @Test
    fun aModelTheServerDoesNotListIsABadRequest() =
        runTest {
            val failure =
                assertFailsWith<ProviderException> {
                    client(FakeTransport(FakeReply.body(fixture))).prepare("nope/absent", load = true, null)
                }

            assertEquals(
                ProviderError.BadRequest("LM Studio at http://localhost:1234 lists no model `nope/absent`"),
                failure.error,
            )
        }

    @Test
    fun aServerThatIsDownAFailedStatusAndABodyThatIsNotTheShapeAreTheirErrors() =
        runTest {
            suspend fun failure(reply: FakeReply): ProviderError =
                assertFailsWith<ProviderException> { client(FakeTransport(reply)).models() }.error

            assertEquals(ProviderError.Network, failure(FakeReply.broken()))
            assertEquals(ProviderError.Auth, failure(FakeReply.error(UNAUTHORIZED)))
            assertEquals(ProviderError.Parse(1), failure(FakeReply.body("<html>not json</html>")))
            assertEquals(ProviderError.Parse(1), failure(FakeReply.body("""{"models":[{"no":"key"}]}""")))
            assertEquals(ModelList(), client(FakeTransport(FakeReply.body("{}"))).models())
        }

    private companion object {
        const val MODEL = "prism-ml/bonsai-27b"
        const val LOADED_CONTEXT = 251_648
        const val MAX_CONTEXT = 262_144
        const val ASKED_CONTEXT = 65_536
        const val TIMEOUT_S = 5
        const val UNAUTHORIZED = 401
    }
}
