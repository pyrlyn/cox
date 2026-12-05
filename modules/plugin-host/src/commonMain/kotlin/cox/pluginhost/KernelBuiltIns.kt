package cox.pluginhost

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * The functions extism's runtime links next to the kernel's: `config_get`, `var_get`, `var_set`, `http_request` and
 * `log_*`, over [kernel]'s blocks.
 *
 * The archive gave extism no config and no allowed hosts, so `config_get` finds nothing and `http_request` always
 * refuses: plugins reach the network through `cox_http`, under the grant.
 */
internal class KernelBuiltIns(
    private val kernel: ExtismKernel,
    private val log: PluginLog?,
) {
    // Vars outlive calls: extism keeps them on the plugin, not in the kernel's memory.
    private val vars = LinkedHashMap<String, ByteArray>()

    /** extism's `get_log_level`: the lowest level written, or `i32::MAX` when nothing is. */
    val logLevel: Int get() = log?.level?.ordinal ?: Int.MAX_VALUE

    fun configGet(key: Long): Long {
        handle(key, "config key")
        kernel.free(key)
        return ExtismKernel.NONE
    }

    fun varGet(key: Long): Long {
        val name = handle(key, "var key").decodeToString()
        val value = vars[name]
        kernel.free(key)
        return value?.let(kernel.memory::write) ?: ExtismKernel.NONE
    }

    fun varSet(
        key: Long,
        value: Long,
    ) {
        val name = handle(key, "var key").decodeToString()
        if (value == ExtismKernel.NONE) {
            vars.remove(name)
            kernel.free(key)
            return
        }
        val bytes = handle(value, "var value")
        val size =
            VAR_ENTRY_BYTES + name.encodeToByteArray().size + bytes.size +
                vars.entries.sumOf { VAR_ENTRY_BYTES + it.key.encodeToByteArray().size + it.value.size }
        if (size > MAX_VAR_BYTES) throw KernelFailure("Variable store is full")
        kernel.free(value)
        kernel.free(key)
        vars[name] = bytes
    }

    fun httpRequest(request: Long): Long {
        val bytes =
            kernel.memory.block(request).takeIf { request == ExtismKernel.NONE || it.isNotEmpty() }
                ?: throw KernelFailure("http_request input is invalid: $request")
        kernel.free(request)
        throw KernelFailure("http_request is not enabled, request to ${url(bytes)} is not allowed")
    }

    private fun url(request: ByteArray): String? =
        try {
            ((Json.parseToJsonElement(request.decodeToString()) as? JsonObject)?.get("url") as? JsonPrimitive)?.content
        } catch (malformed: SerializationException) {
            throw KernelFailure("http_request input is not JSON: ${malformed.message}", malformed)
        }

    fun log(
        level: PluginLog.Level,
        handle: Long,
    ) {
        if (log == null || level < log.level) {
            if (handle == ExtismKernel.NONE || kernel.memory.length(handle) > 0) kernel.free(handle)
            return
        }
        val text = handle(handle, "log message").decodeToString()
        log.write(level, text)
        kernel.free(handle)
    }

    // extism's `memory_handle`: offset 0 is the empty handle, any other offset must start a block.
    private fun handle(
        offset: Long,
        what: String,
    ): ByteArray {
        if (offset == ExtismKernel.NONE) return ByteArray(0)
        if (kernel.memory.length(offset) == 0L) throw KernelFailure("invalid handle offset for $what: $offset")
        return kernel.memory.block(offset)
    }

    private companion object {
        // extism's default `max_var_bytes`, and what it counts per entry besides the bytes: a String and a Vec.
        const val MAX_VAR_BYTES = 1024 * 1024
        const val VAR_ENTRY_BYTES = 48
    }
}
