package cox.pluginhost

/** A kernel function refused its arguments; the guest traps with this message, as extism's host functions bail. */
internal class KernelFailure(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

/** Where a plugin's `log_*` lines go, and from which level up; the levels are extism's, lowest first. */
public class PluginLog(
    public val level: Level,
    private val sink: (Level, String) -> Unit,
) {
    public enum class Level { TRACE, DEBUG, INFO, WARN, ERROR }

    internal fun write(
        level: Level,
        text: String,
    ) = sink(level, text)
}

/**
 * extism's kernel as the plugin sees it through `extism:host/env`: the call's input, its output and its error in
 * [memory], and the built-ins extism's runtime adds in [builtIns]. Each function behaves as extism 1.41.0's does, the
 * version the archive linked; [KERNEL_FUNCTIONS] binds them by import name.
 */
internal class ExtismKernel(
    room: () -> Long,
    log: PluginLog?,
) {
    val memory = KernelMemory(room)
    val builtIns = KernelBuiltIns(this, log)

    var inputOffset = NONE
        private set
    var inputLength = 0L
        private set
    var outputOffset = NONE
        private set
    var outputLength = 0L
        private set
    var errorOffset = NONE
        private set

    /** Forgets every block, the input, the output and the error: the start of a call. */
    fun reset() {
        memory.reset()
        inputOffset = NONE
        inputLength = 0
        outputOffset = NONE
        outputLength = 0
        errorOffset = NONE
    }

    /** Puts [input] in a block and marks it the call's input, as extism does after [reset]. */
    fun setInput(input: ByteArray) = inputSet(memory.write(input), input.size.toLong())

    fun inputSet(
        handle: Long,
        length: Long,
    ) {
        if (!memory.pages.inBounds(handle) || !memory.pages.inBounds(handle + length - 1)) return
        inputOffset = handle
        inputLength = length
    }

    /** [width] input bytes at [offset]; 0 when any is past the input. */
    fun inputLoad(
        offset: Long,
        width: Int,
    ): Long = if (offset < 0 || offset > inputLength - width) 0 else memory.pages.load(inputOffset + offset, width)

    fun outputSet(
        offset: Long,
        length: Long,
    ) {
        if (!memory.pages.inBounds(offset) || !memory.pages.inBounds(offset + length - 1)) return
        outputOffset = offset
        outputLength = length
    }

    /** What the call set as its output, or null when it points past the memory. */
    fun output(): ByteArray? = if (outputOffset == NONE) ByteArray(0) else memory.pages.read(outputOffset, outputLength)

    fun errorSet(handle: Long) {
        if (handle != NONE && !memory.pages.inBounds(handle)) return
        errorOffset = handle
    }

    /** The call's error text: set only when it points at a non-empty block, as extism reads it. */
    fun error(): String? = memory.block(errorOffset).takeIf { it.isNotEmpty() }?.decodeToString()

    fun free(handle: Long) {
        if (handle != NONE && memory.free(handle) && handle == inputOffset) inputLength = 0
    }

    companion object {
        const val NONE: Long = KernelMemory.NONE
    }
}
