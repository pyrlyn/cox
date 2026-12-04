package cox.pluginhost

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class ExtismKernelTest {
    @Test
    fun blocksKeepTheirLengthAndBytesLittleEndian() {
        val blocks = KernelBlocks()
        val block = blocks.alloc(16)

        blocks.store(block, 8, 0x0102030405060708)
        blocks.store(block + 8, 1, 0x1ff)

        assertEquals(16L, blocks.length(block))
        assertEquals(0x08L, blocks.load(block, 1))
        assertEquals(0x0102030405060708, blocks.load(block, 8))
        assertEquals(0xffL, blocks.load(block + 8, 1))
        assertEquals(0L, blocks.length(block + 1))
    }

    @Test
    fun anEmptyAllocationIsNoBlock() {
        assertEquals(ExtismKernel.NONE, KernelBlocks().alloc(0))
    }

    @Test
    fun accessOutsideTheBlocksIsRefused() {
        val blocks = KernelBlocks()
        val block = blocks.alloc(4)

        assertFailsWith<IllegalArgumentException> { blocks.load(block, 8) }
        assertFailsWith<IllegalArgumentException> { blocks.load(ExtismKernel.NONE, 1) }
        assertFailsWith<IllegalArgumentException> { blocks.alloc(-1) }
    }

    @Test
    fun theInputIsReadByIndex() {
        val kernel = ExtismKernel()
        kernel.setInput(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 9))

        assertEquals(9L, kernel.inputLength())
        assertEquals(0x0807060504030201, kernel.inputLoad(0, 8))
        assertEquals(9L, kernel.inputLoad(8, 1))
        assertFailsWith<IllegalArgumentException> { kernel.inputLoad(2, 8) }
    }

    @Test
    fun outputAndErrorAreReadBackAndResetClearsThem() {
        val kernel = ExtismKernel()
        val output = kernel.blocks.write("out".encodeToByteArray())
        kernel.outputSet(output, 3)
        kernel.errorSet(kernel.blocks.write("bad".encodeToByteArray()))

        assertContentEquals("out".encodeToByteArray(), kernel.output())
        assertEquals("bad", kernel.error())

        kernel.reset()

        assertContentEquals(ByteArray(0), kernel.output())
        assertNull(kernel.error())
        assertEquals(0L, kernel.blocks.length(output))
    }

    @Test
    fun memoryGrowsPastItsFirstSize() {
        val blocks = KernelBlocks()
        val big = blocks.alloc(200_000)

        blocks.store(big + 199_992, 8, -1)

        assertEquals(-1L, blocks.load(big + 199_992, 8))
    }
}
