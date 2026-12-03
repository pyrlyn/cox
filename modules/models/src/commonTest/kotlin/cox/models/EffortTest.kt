package cox.models

import cox.protocol.Effort
import kotlin.test.Test
import kotlin.test.assertEquals

class EffortTest {
    // api, adaptive thinking declared, effort parameter declared, and what is sent: `null` for no effort at all,
    // else whether adaptive thinking goes with the level.
    private class Row(
        val api: Api,
        val adaptive: Boolean?,
        val param: Boolean?,
        val sent: Boolean?,
    )

    private val table =
        listOf(
            Row(Api.ANTHROPIC, null, null, false),
            Row(Api.ANTHROPIC, false, null, false),
            Row(Api.ANTHROPIC, true, null, true),
            Row(Api.ANTHROPIC, null, true, false),
            Row(Api.RESPONSES, null, null, false),
            Row(Api.RESPONSES, true, null, false),
            Row(Api.RESPONSES, null, false, false),
            Row(Api.CHAT, null, null, null),
            Row(Api.CHAT, null, false, null),
            Row(Api.CHAT, true, null, null),
            Row(Api.CHAT, null, true, false),
            Row(Api.CHAT, true, true, false),
            Row(Api.JEV, null, null, null),
            Row(Api.JEV, true, true, null),
        )

    @Test
    fun effortForMatchesTheTableOfApiEffortAndCapabilities() {
        for (effort in Effort.entries) {
            for (row in table) {
                val caps = Capabilities(adaptiveThinking = row.adaptive, reasoningEffortParam = row.param)
                val want = row.sent?.let { WireEffort(effort, adaptiveThinking = it) }

                assertEquals(want, effortFor(row.api, effort, caps), "${row.api} $effort ${row.adaptive} ${row.param}")
            }
        }
    }

    @Test
    fun aConfiguredModelDeclaresItsEffortParameterAndItsImages() {
        val model = cox.protocol.ProviderModel("m", reasoningEffort = true, images = false)

        assertEquals(Capabilities(reasoningEffortParam = true, images = false), Capabilities.declaredBy(model))
    }
}
