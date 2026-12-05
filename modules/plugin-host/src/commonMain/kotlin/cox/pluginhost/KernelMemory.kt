package cox.pluginhost

/** The kernel could not grow its memory within the plugin's cap: extism's `oom`. */
internal class KernelOutOfMemory(
    length: Long,
) : Exception("cannot allocate $length bytes of kernel memory within the plugin's memory cap")

/**
 * The memory of extism's kernel (`extism/kernel/src/lib.rs` at v1.41.0, the archive's extism): blocks a guest and
 * the host exchange data in, outside the guest's own memory. A handle is the offset of a block's first byte; 0 is
 * no block.
 *
 * It keeps extism's rules rather than its layout. Allocation bumps a position and reuses a freed block, split when
 * it is 128 bytes or more too large, only when bumping would need more memory. [reset] forgets every block and keeps
 * the [pages].
 */
internal class KernelMemory(
    /** The most bytes the kernel may hold now: the plugin's cap less what the guest's own memory holds. */
    room: () -> Long,
) {
    private class Block(
        val offset: Long,
        var size: Long,
        var used: Long,
        var active: Boolean,
    )

    /** The bytes the blocks live in; loads and stores reach all of them, not only blocks. */
    val pages = KernelPages(room)

    /** The bytes extism's kernel would hold: whole pages, which is what counts against the cap. */
    val size: Long get() = pages.size

    private var top = FIRST_OFFSET
    private val blocks = HashMap<Long, Block>()
    private val order = ArrayList<Block>()

    fun alloc(length: Long): Long {
        // A negative length is a u64 past any memory.
        if (length !in 0L..Int.MAX_VALUE.toLong()) throw KernelOutOfMemory(length)
        return when {
            length == 0L -> NONE
            top + length <= pages.size -> bump(length)
            else -> reuse(length) ?: bump(length.also { pages.grow(top + it, it) })
        }
    }

    private fun bump(length: Long): Long {
        val block = Block(top, length, length, active = true)
        blocks[top] = block
        order += block
        top += length
        return block.offset
    }

    private fun reuse(length: Long): Long? {
        val index = order.indexOfFirst { !it.active && it.size >= length }
        if (index < 0) return null
        val free = order[index]
        val block =
            if (free.size - length >= SPLIT_EXCESS) {
                free.size -= length
                Block(free.offset + free.size, length, length, active = true).also {
                    blocks[it.offset] = it
                    order.add(index + 1, it)
                }
            } else {
                free
            }
        block.used = length
        block.active = true
        return block.offset
    }

    /** Marks the block at [handle] free; true when there was an active one. */
    fun free(handle: Long): Boolean {
        val block = blocks[handle]?.takeIf { it.active } ?: return false
        block.active = false
        return true
    }

    /** The bytes in use of the active block at [handle], or 0 when none starts there. */
    fun length(handle: Long): Long = blocks[handle]?.takeIf { it.active }?.used ?: 0

    /** A new block holding [data], or no block for no data: how the host hands the guest bytes. */
    fun write(data: ByteArray): Long {
        val handle = alloc(data.size.toLong())
        if (handle != NONE) pages.copyIn(handle, data)
        return handle
    }

    /** The bytes of the active block at [handle]; empty when there is none. */
    fun block(handle: Long): ByteArray = pages.read(handle, length(handle)) ?: ByteArray(0)

    /** Forgets every block and zeroes what they held; the memory keeps its size. */
    fun reset() {
        pages.zero(top)
        blocks.clear()
        order.clear()
        top = FIRST_OFFSET
    }

    companion object {
        /** No block: what `alloc(0)` returns, and an unset input, output or error. */
        const val NONE: Long = 0

        /** A WebAssembly page, the unit extism's kernel grows by. */
        const val PAGE_BYTES: Int = 64 * 1024

        // extism keeps its root record at the start of the memory, so no block starts before it.
        const val FIRST_OFFSET: Long = 64

        // extism splits a reused block when the rest would be at least this large.
        private const val SPLIT_EXCESS = 128L
    }
}

/**
 * The kernel's bytes, grown by whole pages and only within [room]. A load or store past them reads 0 or does
 * nothing, as extism's bounds checks do.
 */
internal class KernelPages(
    private val room: () -> Long,
) {
    private var bytes = ByteArray(KernelMemory.PAGE_BYTES)

    var size: Long = KernelMemory.PAGE_BYTES.toLong()
        private set

    /** Grows to hold [needed] bytes for an allocation of [length], or fails it when the cap has no room. */
    fun grow(
        needed: Long,
        length: Long,
    ) {
        val pages = (needed + KernelMemory.PAGE_BYTES - 1) / KernelMemory.PAGE_BYTES
        val wanted = pages * KernelMemory.PAGE_BYTES
        if (wanted > Int.MAX_VALUE || wanted > room()) throw KernelOutOfMemory(length)
        // The backing array grows ahead of the counted size so that page-by-page growth does not copy every time.
        if (wanted > bytes.size) {
            bytes = bytes.copyOf(maxOf(wanted, minOf(bytes.size * GROWTH, Int.MAX_VALUE.toLong())).toInt())
        }
        size = wanted
    }

    /** Whether [offset] lies where blocks can be: extism's `pointer_in_bounds`. */
    fun inBounds(offset: Long): Boolean = offset in KernelMemory.FIRST_OFFSET until size

    /** [width] bytes at [offset], little-endian; 0 when they are past the memory. */
    fun load(
        offset: Long,
        width: Int,
    ): Long {
        if (!fits(offset, width.toLong())) return 0
        var value = 0L
        for (index in width - 1 downTo 0) {
            value = (value shl Byte.SIZE_BITS) or (bytes[offset.toInt() + index].toLong() and BYTE_MASK)
        }
        return value
    }

    /** The low [width] bytes of [value] at [offset], little-endian; nothing when they are past the memory. */
    fun store(
        offset: Long,
        width: Int,
        value: Long,
    ) {
        if (!fits(offset, width.toLong())) return
        for (index in 0 until width) bytes[offset.toInt() + index] = (value ushr (index * Byte.SIZE_BITS)).toByte()
    }

    /** The [length] bytes at [offset], or null when they are past the memory. */
    fun read(
        offset: Long,
        length: Long,
    ): ByteArray? =
        when {
            length == 0L -> ByteArray(0)
            fits(offset, length) -> bytes.copyOfRange(offset.toInt(), (offset + length).toInt())
            else -> null
        }

    fun copyIn(
        offset: Long,
        data: ByteArray,
    ) {
        data.copyInto(bytes, offset.toInt())
    }

    /** Zeroes what blocks held, up to [end]. */
    fun zero(end: Long) = bytes.fill(0, KernelMemory.FIRST_OFFSET.toInt(), end.toInt())

    // Written so that a guest's offset near Long.MAX_VALUE cannot overflow into range.
    private fun fits(
        offset: Long,
        length: Long,
    ): Boolean = offset >= KernelMemory.FIRST_OFFSET && length >= 0 && length <= size && offset <= size - length

    private companion object {
        const val BYTE_MASK = 0xffL
        const val GROWTH = 2L
    }
}
