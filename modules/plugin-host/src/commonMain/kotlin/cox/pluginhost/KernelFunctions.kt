package cox.pluginhost

/** The two value types the kernel's signatures use. */
internal enum class WasmType { I32, I64 }

/**
 * One `extism:host/env` function: its signature and its body over the kernel. Arguments arrive as [Long]s (an `i32`
 * sign-extended) and the result leaves as one, which the engine narrows to [result]'s type.
 */
internal class KernelFunction(
    val parameters: List<WasmType>,
    val result: WasmType?,
    val body: (ExtismKernel, LongArray) -> Long,
)

private val I32 = WasmType.I32
private val I64 = WasmType.I64

// A u8 as extism's `store_u8` takes it: the low byte of the i32.
private const val BYTE_MASK = 0xffL

private fun returning(
    parameters: List<WasmType>,
    result: WasmType,
    body: (ExtismKernel, LongArray) -> Long,
) = KernelFunction(parameters, result, body)

private fun doing(
    parameters: List<WasmType>,
    body: (ExtismKernel, LongArray) -> Unit,
) = KernelFunction(parameters, null) { kernel, args -> 0L.also { body(kernel, args) } }

/**
 * Every function extism 1.41.0 links under `extism:host/env`: the kernel module's exports, then the runtime's
 * built-ins. A guest importing any other name from that module fails to load, as it did on extism.
 */
internal val KERNEL_FUNCTIONS: Map<String, KernelFunction> =
    mapOf(
        "alloc" to returning(listOf(I64), I64) { k, a -> k.memory.alloc(a[0]) },
        "free" to doing(listOf(I64)) { k, a -> k.free(a[0]) },
        "length" to returning(listOf(I64), I64) { k, a -> k.memory.length(a[0]) },
        "length_unsafe" to returning(listOf(I64), I64) { k, a -> k.memory.length(a[0]) },
        "load_u8" to returning(listOf(I64), I32) { k, a -> k.memory.pages.load(a[0], Byte.SIZE_BYTES) },
        "load_u64" to returning(listOf(I64), I64) { k, a -> k.memory.pages.load(a[0], Long.SIZE_BYTES) },
        "store_u8" to
            doing(listOf(I64, I32)) { k, a -> k.memory.pages.store(a[0], Byte.SIZE_BYTES, a[1] and BYTE_MASK) },
        "store_u64" to doing(listOf(I64, I64)) { k, a -> k.memory.pages.store(a[0], Long.SIZE_BYTES, a[1]) },
        "input_load_u8" to returning(listOf(I64), I32) { k, a -> k.inputLoad(a[0], Byte.SIZE_BYTES) },
        "input_load_u64" to returning(listOf(I64), I64) { k, a -> k.inputLoad(a[0], Long.SIZE_BYTES) },
        "input_set" to doing(listOf(I64, I64)) { k, a -> k.inputSet(a[0], a[1]) },
        "input_length" to returning(emptyList(), I64) { k, _ -> k.inputLength },
        "input_offset" to returning(emptyList(), I64) { k, _ -> k.inputOffset },
        "output_set" to doing(listOf(I64, I64)) { k, a -> k.outputSet(a[0], a[1]) },
        "output_length" to returning(emptyList(), I64) { k, _ -> k.outputLength },
        "output_offset" to returning(emptyList(), I64) { k, _ -> k.outputOffset },
        "reset" to doing(emptyList()) { k, _ -> k.reset() },
        "error_set" to doing(listOf(I64)) { k, a -> k.errorSet(a[0]) },
        "error_get" to returning(emptyList(), I64) { k, _ -> k.errorOffset },
        "memory_bytes" to returning(emptyList(), I64) { k, _ -> k.memory.size },
        "config_get" to returning(listOf(I64), I64) { k, a -> k.builtIns.configGet(a[0]) },
        "var_get" to returning(listOf(I64), I64) { k, a -> k.builtIns.varGet(a[0]) },
        "var_set" to doing(listOf(I64, I64)) { k, a -> k.builtIns.varSet(a[0], a[1]) },
        "http_request" to returning(listOf(I64, I64), I64) { k, a -> k.builtIns.httpRequest(a[0]) },
        // Never a request, so never a status or headers.
        "http_status_code" to returning(emptyList(), I32) { _, _ -> 0 },
        "http_headers" to returning(emptyList(), I64) { _, _ -> ExtismKernel.NONE },
        "log_trace" to doing(listOf(I64)) { k, a -> k.builtIns.log(PluginLog.Level.TRACE, a[0]) },
        "log_debug" to doing(listOf(I64)) { k, a -> k.builtIns.log(PluginLog.Level.DEBUG, a[0]) },
        "log_info" to doing(listOf(I64)) { k, a -> k.builtIns.log(PluginLog.Level.INFO, a[0]) },
        "log_warn" to doing(listOf(I64)) { k, a -> k.builtIns.log(PluginLog.Level.WARN, a[0]) },
        "log_error" to doing(listOf(I64)) { k, a -> k.builtIns.log(PluginLog.Level.ERROR, a[0]) },
        "get_log_level" to returning(emptyList(), I32) { k, _ -> k.builtIns.logLevel.toLong() },
    )
