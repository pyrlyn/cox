package cox.pluginhost

/**
 * The smallest host side of extism's kernel (`extism:host/env`) that lets a plugin built on extism's PDKs run
 * `cox_init` and a call: data blocks, their loads and stores, the call's input, its output and its error.
 *
 * This is the readiness benchmark's stand-in, not the host K7k builds: blocks live in one Kotlin array that
 * [reset] empties before each call, and `free` keeps nothing. Like extism's own kernel, the blocks are outside the
 * guest's memory, so every byte a guest reads or writes crosses one host call per 8 bytes.
 */
internal class ExtismKernel {
    val blocks = KernelBlocks()
    private var input = ByteArray(0)
    private var output: Long = NONE
    private var outputLength: Long = 0
    private var error: Long = NONE

    /** Forgets every block, the output and the error: the start of a call. */
    fun reset() {
        blocks.reset()
        output = NONE
        outputLength = 0
        error = NONE
    }

    /** Sets the input of the next call; it stays readable until the next one. */
    fun setInput(bytes: ByteArray) {
        input = bytes
    }

    fun inputLength(): Long = input.size.toLong()

    /** [size] input bytes at [index], little-endian, as `input_load_u8` and `input_load_u64` read them. */
    fun inputLoad(
        index: Long,
        size: Int,
    ): Long {
        require(index >= 0 && index + size <= input.size) { "$size input bytes at $index are past its end" }
        return input.readLittleEndian(index.toInt(), size)
    }

    fun outputSet(
        offset: Long,
        length: Long,
    ) {
        blocks.checked(offset, length)
        output = offset
        outputLength = length
    }

    fun errorSet(offset: Long) {
        require(offset == NONE || blocks.length(offset) > 0) { "no block at $offset" }
        error = offset
    }

    /** What the last call set as its output; empty when it set none. */
    fun output(): ByteArray = if (output == NONE) ByteArray(0) else blocks.read(output, outputLength)

    /** The text the last call set as its error, or null. */
    fun error(): String? = if (error == NONE) null else blocks.read(error, blocks.length(error)).decodeToString()

    companion object {
        /** No block: what `alloc(0)` returns, and an unset output or error. */
        const val NONE: Long = 0
    }
}

/** The kernel's memory: blocks handed out from one growing array, every access checked against what was handed out. */
internal class KernelBlocks {
    private var memory = ByteArray(INITIAL_BYTES)
    private var top = FIRST_OFFSET
    private val lengths = HashMap<Long, Long>()

    fun reset() {
        top = FIRST_OFFSET
        lengths.clear()
    }

    fun alloc(length: Long): Long {
        require(length >= 0 && top + length <= MAX_BYTES) { "cannot allocate $length bytes" }
        if (length == 0L) return ExtismKernel.NONE
        val offset = top
        top += length
        if (top > memory.size) {
            var size = memory.size.toLong()
            while (size < top) size *= 2
            memory = memory.copyOf(size.coerceAtMost(MAX_BYTES).toInt())
        }
        lengths[offset] = length
        return offset
    }

    /** The length of the block at [offset], or 0 when no block starts there. */
    fun length(offset: Long): Long = lengths[offset] ?: 0

    fun free(offset: Long) {
        lengths.remove(offset)
    }

    /** [size] bytes at [offset], little-endian, as `load_u8` and `load_u64` read them. */
    fun load(
        offset: Long,
        size: Int,
    ): Long = memory.readLittleEndian(checked(offset, size.toLong()), size)

    /** The low [size] bytes of [value] at [offset], little-endian, as `store_u8` and `store_u64` write them. */
    fun store(
        offset: Long,
        size: Int,
        value: Long,
    ) {
        val start = checked(offset, size.toLong())
        for (index in 0 until size) memory[start + index] = (value ushr (index * Byte.SIZE_BITS)).toByte()
    }

    /** A new block holding [bytes]: how the host hands a guest a reply. */
    fun write(bytes: ByteArray): Long {
        val offset = alloc(bytes.size.toLong())
        if (offset != ExtismKernel.NONE) bytes.copyInto(memory, offset.toInt())
        return offset
    }

    fun read(
        offset: Long,
        length: Long,
    ): ByteArray {
        val start = checked(offset, length)
        return memory.copyOfRange(start, start + length.toInt())
    }

    /** [offset] as an index, when [size] bytes from it lie inside the blocks handed out since the last reset. */
    fun checked(
        offset: Long,
        size: Long,
    ): Int {
        require(size >= 0 && offset >= FIRST_OFFSET && offset + size <= top) {
            "$size bytes at $offset are outside every block"
        }
        return offset.toInt()
    }

    private companion object {
        // Offset 0 means "no block", so blocks start past it.
        const val FIRST_OFFSET: Long = 8
        const val INITIAL_BYTES = 64 * 1024
        const val MAX_BYTES: Long = 64L * 1024 * 1024
    }
}

private const val BYTE_MASK = 0xffL

private fun ByteArray.readLittleEndian(
    start: Int,
    size: Int,
): Long {
    var value = 0L
    for (index in size - 1 downTo 0) value = (value shl Byte.SIZE_BITS) or (this[start + index].toLong() and BYTE_MASK)
    return value
}
