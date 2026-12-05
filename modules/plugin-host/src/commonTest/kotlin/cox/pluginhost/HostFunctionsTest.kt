package cox.pluginhost

import cox.pluginapi.AbiError
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class HostFunctionsTest {
    private val call = HostCall("example", "cox_hook")

    @Test
    fun everyAbiImportIsStubbedWithTheArchiveRefusal() {
        val stubs = HostFunctions.stubs()

        assertEquals(13, HostFunctions.IMPORTS.size)
        for (import in HostFunctions.IMPORTS) {
            val reply = assertNotNull(stubs[import], import.name).invoke(call, ByteArray(0)).decodeToString()
            assertEquals(
                """{"Err":{"kind":"failed","message":"`${import.name}` is not available in this cox"}}""",
                reply,
            )
        }
        assertNull(stubs[HostImport(HostFunctions.HOST_MODULE, "cox_unknown")], "a name outside ABI v1 does not link")
    }

    @Test
    fun aFilledImportAnswersInsteadOfItsStub() {
        val kvGet = HostImport(HostFunctions.HOST_MODULE, "cox_kv_get")
        val functions =
            HostFunctions.stubs().with(kvGet) { served, argument ->
                HostReplies.ok(JsonPrimitive("${served.export} ${argument.decodeToString()}"))
            }

        assertEquals(
            """{"Ok":"cox_hook \"turns\""}""",
            functions[kvGet]?.invoke(call, "\"turns\"".encodeToByteArray())?.decodeToString(),
        )
        assertFailsWith<IllegalArgumentException> {
            functions.with(HostImport("cox:host/v2", "cox_kv_get")) { _, _ -> HostReplies.ok() }
        }
    }

    @Test
    fun repliesUseSerdesResultEnvelope() {
        assertEquals("""{"Ok":null}""", HostReplies.ok().decodeToString())
        assertEquals(
            """{"Err":{"kind":"not_in_this_context"}}""",
            HostReplies.err(AbiError.NotInThisContext).decodeToString(),
        )
    }
}
