package cox.pluginhost

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class KernelMemoryTest {
    private fun memory(room: Long = Long.MAX_VALUE) = KernelMemory { room }

    @Test
    fun blocksKeepTheirLengthAndBytesLittleEndian() {
        val memory = memory()
        val block = memory.alloc(16)

        memory.pages.store(block, 8, 0x0102030405060708)
        memory.pages.store(block + 8, 1, 0xff)

        assertEquals(16L, memory.length(block))
        assertEquals(0x08L, memory.pages.load(block, 1))
        assertEquals(0x0102030405060708, memory.pages.load(block, 8))
        assertEquals(0xffL, memory.pages.load(block + 8, 1))
        assertEquals(0L, memory.length(block + 1), "a handle is a block's first byte")
    }

    @Test
    fun anEmptyAllocationIsNoBlock() {
        assertEquals(KernelMemory.NONE, memory().alloc(0))
        assertEquals(KernelMemory.NONE, memory().write(ByteArray(0)))
    }

    @Test
    fun accessPastTheMemoryReadsZeroAndWritesNothing() {
        val memory = memory()
        val end = memory.size

        memory.pages.store(end - 4, 8, -1)

        assertEquals(0L, memory.pages.load(end - 4, 8))
        assertEquals(0L, memory.pages.load(KernelMemory.NONE, 1))
        assertEquals(0L, memory.pages.load(Long.MAX_VALUE - 2, 8), "an offset near the top must not wrap")
        assertEquals(0L, memory.pages.load(-8, 8))
    }

    @Test
    fun accessOutsideBlocksButInsideTheMemoryIsAllowed() {
        val memory = memory()
        val block = memory.alloc(4)

        // extism checks only that the bytes lie in its memory, so a guest may read past its block.
        memory.pages.store(block + 100, 8, 42)

        assertEquals(42L, memory.pages.load(block + 100, 8))
    }

    @Test
    fun aFreedBlockHasNoLengthAndIsReusedOnlyWhenTheMemoryIsFull() {
        val memory = memory()
        val first = memory.alloc(1000)
        memory.free(first)

        val second = memory.alloc(1000)

        assertEquals(0L, memory.length(first))
        assertNotEquals(first, second, "bumping is preferred while the memory has room")
        val filler = memory.alloc(memory.size - second - 1000)
        assertTrue(filler > second)
        assertEquals(first, memory.alloc(990), "a full memory reuses the freed block whole")
    }

    @Test
    fun aFreedBlockMuchLargerThanTheRequestIsSplitAtItsEnd() {
        val memory = memory()
        val big = memory.alloc(4096)
        memory.free(big)
        memory.alloc(memory.size - big - 4096)

        val reused = memory.alloc(100)

        assertEquals(big + 4096 - 100, reused)
        assertEquals(100L, memory.length(reused))
        assertEquals(0L, memory.length(big))
        assertEquals(big + 996, memory.alloc(3000), "the free rest is split again")
    }

    @Test
    fun theMemoryGrowsByPagesWithinItsRoom() {
        val memory = memory(room = 3L * KernelMemory.PAGE_BYTES)
        val big = memory.alloc(100_000)

        memory.pages.store(big + 99_992, 8, -1)

        assertEquals(-1L, memory.pages.load(big + 99_992, 8))
        assertEquals(2L * KernelMemory.PAGE_BYTES, memory.size)
        assertFailsWith<KernelOutOfMemory> { memory.alloc(2L * KernelMemory.PAGE_BYTES) }
        assertFailsWith<KernelOutOfMemory> { memory.alloc(-1) }
    }

    @Test
    fun resetForgetsEveryBlockAndZeroesItsBytes() {
        val memory = memory()
        val block = memory.write("abc".encodeToByteArray())

        memory.reset()

        assertEquals(0L, memory.length(block))
        assertEquals(0L, memory.pages.load(block, 1))
        assertEquals(block, memory.alloc(3), "positions start over")
        assertContentEquals(ByteArray(0), memory.block(KernelMemory.NONE))
    }
}
