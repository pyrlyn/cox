package cox.pluginhost

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The kernel's functions as extism 1.41.0 defines them, called through [KERNEL_FUNCTIONS] as a guest calls them. */
class ExtismKernelTest {
    private fun kernel(log: PluginLog? = null) = ExtismKernel(room = { Long.MAX_VALUE }, log = log)

    private fun ExtismKernel.call(
        name: String,
        vararg args: Long,
    ): Long = KERNEL_FUNCTIONS.getValue(name).body(this, args)

    private fun ExtismKernel.text(text: String): Long = memory.write(text.encodeToByteArray())

    @Test
    fun theInputIsABlockReadByIndexAndZeroPastItsEnd() {
        val kernel = kernel()
        kernel.setInput(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 9))

        assertEquals(9L, kernel.call("input_length"))
        assertEquals(0x0807060504030201, kernel.call("input_load_u64", 0))
        assertEquals(9L, kernel.call("input_load_u8", 8))
        assertEquals(0L, kernel.call("input_load_u64", 2), "eight bytes from 2 run past the input")
        assertEquals(0L, kernel.call("input_load_u8", 9))
        assertEquals(0L, kernel.call("input_load_u8", -1))
        assertEquals(9L, kernel.call("length", kernel.call("input_offset")))
    }

    @Test
    fun freeingTheInputBlockEmptiesTheInput() {
        val kernel = kernel()
        kernel.setInput("abc".encodeToByteArray())

        kernel.call("free", kernel.call("input_offset"))

        assertEquals(0L, kernel.call("input_length"))
    }

    @Test
    fun outputIsSetOnlyInsideTheMemory() {
        val kernel = kernel()
        val block = kernel.text("out")

        kernel.call("output_set", kernel.memory.size + 8, 3)
        assertContentEquals(ByteArray(0), kernel.output(), "a range past the memory is ignored")

        kernel.call("output_set", block, 3)
        assertContentEquals("out".encodeToByteArray(), kernel.output())
        assertEquals(block, kernel.call("output_offset"))
        assertEquals(3L, kernel.call("output_length"))
    }

    @Test
    fun anErrorCountsOnlyWhenItPointsAtANonEmptyBlock() {
        val kernel = kernel()
        val message = kernel.text("bad")

        kernel.call("error_set", kernel.memory.size + 8)
        assertNull(kernel.error(), "an offset past the memory is ignored")
        kernel.call("error_set", message + 1)
        assertNull(kernel.error(), "an offset inside a block is kept but has no length")
        kernel.call("error_set", message)
        assertEquals("bad", kernel.error())
        assertEquals(message, kernel.call("error_get"))
        kernel.call("error_set", 0)
        assertNull(kernel.error())
    }

    @Test
    fun resetForgetsTheCallButNotTheVars() {
        val kernel = kernel()
        kernel.setInput("in".encodeToByteArray())
        kernel.call("output_set", kernel.text("out"), 3)
        kernel.call("error_set", kernel.text("bad"))
        kernel.call("var_set", kernel.text("k"), kernel.text("v"))

        kernel.call("reset")

        assertEquals(0L, kernel.call("input_length"))
        assertContentEquals(ByteArray(0), kernel.output())
        assertNull(kernel.error())
        assertContentEquals("v".encodeToByteArray(), kernel.memory.block(kernel.call("var_get", kernel.text("k"))))
    }

    @Test
    fun varsAreSetReadAndDeletedAndTheirStoreIsCapped() {
        val kernel = kernel()

        assertEquals(KernelMemory.NONE, kernel.call("var_get", kernel.text("missing")))
        kernel.call("var_set", kernel.text("k"), kernel.text("v"))
        kernel.call("var_set", kernel.text("k"), 0)
        assertEquals(KernelMemory.NONE, kernel.call("var_get", kernel.text("k")))

        val big = kernel.memory.write(ByteArray(1024 * 1024))
        val full = assertFailsWith<KernelFailure> { kernel.call("var_set", kernel.text("big"), big) }
        assertEquals("Variable store is full", full.message)
        assertFailsWith<KernelFailure> { kernel.call("var_get", 12345) }
    }

    @Test
    fun configIsEmptyAndHttpIsRefused() {
        val kernel = kernel()

        assertEquals(KernelMemory.NONE, kernel.call("config_get", kernel.text("key")))
        val refused =
            assertFailsWith<KernelFailure> {
                kernel.call("http_request", kernel.text("""{"url":"https://example.com"}"""), 0)
            }
        assertEquals("http_request is not enabled, request to https://example.com is not allowed", refused.message)
        assertEquals(0L, kernel.call("http_status_code"))
        assertEquals(KernelMemory.NONE, kernel.call("http_headers"))
    }

    @Test
    fun logLinesReachTheSinkFromItsLevelUp() {
        val lines = ArrayList<String>()
        val kernel = kernel(PluginLog(PluginLog.Level.INFO) { level, text -> lines += "$level $text" })

        kernel.call("log_debug", kernel.text("hidden"))
        kernel.call("log_warn", kernel.text("shown"))

        assertEquals(listOf("WARN shown"), lines)
        assertEquals(
            PluginLog.Level.INFO.ordinal
                .toLong(),
            kernel.call("get_log_level"),
        )
        assertEquals(Int.MAX_VALUE.toLong(), kernel().call("get_log_level"), "no log is extism's level OFF")
        assertFailsWith<KernelFailure> { kernel.call("log_error", 12345) }
    }

    @Test
    fun storeU8KeepsTheLowByteAndLoadU8ReadsItUnsigned() {
        val kernel = kernel()
        val block = kernel.call("alloc", 1)

        kernel.call("store_u8", block, 0x1ff)

        assertEquals(0xffL, kernel.call("load_u8", block))
    }

    @Test
    fun everyKernelExportAndBuiltInIsBound() {
        val names = KERNEL_FUNCTIONS.keys

        assertTrue(names.containsAll(listOf("alloc", "free", "length", "load_u8", "store_u64", "output_set")))
        assertTrue(names.containsAll(listOf("error_set", "error_get", "config_get", "var_get", "var_set", "log_info")))
        assertEquals(32, names.size)
    }
}
