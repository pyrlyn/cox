package cox.pluginapi

import kotlin.test.Test
import kotlin.test.assertEquals

class CapabilityLinesTest {
    @Test
    fun aListEntryIsItsKindAndItemAndReadsBack() {
        val lines = listOf("kv", "net:api.github.com", "invoke:bash", "net:*.example.com", "network")

        assertEquals("invoke:bash", CapabilityLines.entry(CapabilityLines.INVOKE, "bash"))
        assertEquals(listOf("api.github.com", "*.example.com"), CapabilityLines.items(CapabilityLines.NET, lines))
        // An item may hold the separator itself, as `ui.render:tool:read` does.
        assertEquals(listOf("tool:read"), CapabilityLines.items("ui.render", listOf("ui.render:tool:read")))
    }
}
