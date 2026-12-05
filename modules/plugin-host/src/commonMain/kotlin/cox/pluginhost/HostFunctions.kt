package cox.pluginhost

import cox.pluginapi.AbiError
import cox.pluginapi.AbiJson
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject

/** One import a plugin may link against: a module and a function name, as the guest's import section spells them. */
public data class HostImport(
    val module: String,
    val name: String,
)

/** The call a host function serves: whose plugin and which of its exports is running, which K7h's checks need. */
public class HostCall(
    public val pluginId: String,
    public val export: String,
)

/**
 * One cox host function. At the WebAssembly level each is `(i64) -> i64`: the guest passes a kernel block with its
 * argument, and gets a new block with the reply, `{"Ok": value}` or `{"Err": AbiError}` (see [HostReplies]). It runs
 * on the plugin's worker, inside the guest's call.
 */
public fun interface HostFunction {
    /** Answers [argument], the bytes of the guest's block (empty when its offset was no block). */
    public fun invoke(
        call: HostCall,
        argument: ByteArray,
    ): ByteArray
}

/**
 * The `cox:host/v1` and `cox:desktop/v1` functions a plugin links against: the seam the host functions (K7h) fill.
 * Every import ABI v1 names is always there, so a guest built with an SDK links whatever it imports; one that is
 * not filled answers `Err(Failed)` instead of failing the load, as the archive did.
 */
public class HostFunctions private constructor(
    private val functions: Map<HostImport, HostFunction>,
) {
    /** The function behind [import], or null for a name ABI v1 does not have, which fails the plugin's link. */
    public operator fun get(import: HostImport): HostFunction? = functions[import]

    /** These functions with [function] behind [import], which must be one of [IMPORTS]. */
    public fun with(
        import: HostImport,
        function: HostFunction,
    ): HostFunctions {
        require(import in IMPORTS) { "${import.module} ${import.name} is not an ABI v1 import" }
        return HostFunctions(functions + (import to function))
    }

    public companion object {
        public const val HOST_MODULE: String = "cox:host/v1"
        public const val DESKTOP_MODULE: String = "cox:desktop/v1"

        /** Every import ABI v1 names (the archive's `hostfn.rs`). */
        public val IMPORTS: List<HostImport> =
            listOf(
                "cox_log",
                "cox_notify",
                "cox_kv_get",
                "cox_kv_put",
                "cox_kv_delete",
                "cox_context",
                "cox_invoke_tool",
                "cox_model_call",
                "cox_http",
                "cox_output",
                "cox_cancelled",
                "cox_redraw",
            ).map { HostImport(HOST_MODULE, it) } + HostImport(DESKTOP_MODULE, "cox_desktop_notify")

        /** Every import filled with a refusal: what a plugin sees before K7h. */
        public fun stubs(): HostFunctions =
            HostFunctions(
                IMPORTS.associateWith { import ->
                    val reply = HostReplies.err(AbiError.Failed("`${import.name}` is not available in this cox"))
                    HostFunction { _, _ -> reply }
                },
            )
    }
}

/** The envelope every host function answers in: serde's encoding of the archive's `Result<Value, AbiError>`. */
public object HostReplies {
    /**
     * `{"Ok": value}`. The archive's value was a `serde_json::Value`, whose objects keep their keys in byte order,
     * so every object in [value] is written that way, at every depth, and a guest sees the bytes it saw.
     */
    public fun ok(value: JsonElement = JsonNull): ByteArray = encode(JsonObject(mapOf(OK to sortedKeys(value))))

    public fun err(error: AbiError): ByteArray =
        encode(JsonObject(mapOf(ERR to AbiJson.encodeToJsonElement(AbiError.serializer(), error))))

    private fun encode(reply: JsonObject): ByteArray =
        AbiJson.encodeToString(JsonObject.serializer(), reply).encodeToByteArray()

    private const val OK = "Ok"
    private const val ERR = "Err"
}
