package cox.pluginhost

import cox.pluginapi.AgentDecl
import cox.pluginapi.AgentMode
import cox.pluginapi.BufferAccess
import cox.pluginapi.Capabilities
import cox.pluginapi.CloudAgentDecl
import cox.pluginapi.CloudBackend
import cox.pluginapi.DesktopCaps
import cox.pluginapi.ExternalAgentDecl
import cox.pluginapi.GitAccess
import cox.pluginapi.IdeCaps
import cox.pluginapi.ModelTier
import cox.pluginapi.PluginManifest
import cox.pluginapi.SkillDecl
import cox.pluginapi.TerminalCaps
import cox.pluginapi.UiCaps
import cox.protocol.GrantScope
import cox.protocol.PluginGrant
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

// Ported from the archive's `grant.rs` tests.
class GrantsTest {
    private fun manifest(caps: Capabilities = Capabilities()) =
        PluginManifest(
            api = 1u,
            id = "demo",
            version = "0.1.0",
            name = "Demo",
            wasm = "plugin.wasm",
            capabilities = caps,
        )

    private fun grant(
        digest: String,
        vararg caps: String,
        source: JsonObject = JsonObject(emptyMap()),
    ) = PluginGrant(
        pluginId = "demo",
        scope = GrantScope.User,
        digest = digest,
        capabilities = JsonArray(caps.map(::JsonPrimitive)),
        enabled = true,
        source = source,
        decidedAt = "2026-09-26T00:00:00Z",
    )

    private fun linkedGrant(vararg caps: String) =
        grant(LINK_DIGEST, *caps, source = JsonObject(mapOf("kind" to JsonPrimitive("link"))))

    private fun needs(
        added: List<String>,
        removed: List<String> = emptyList(),
    ) = GrantVerdict.NeedsApproval(added, removed)

    @Test
    fun aNarrowerRequestNeedsNoReapproval() {
        val m = manifest(Capabilities(kv = true, model = ModelTier.Cheap))

        assertEquals(GrantVerdict.Granted, checkGrant(m, "d1", grant("d1", "kv", "model:code", "net:api.github.com")))
    }

    @Test
    fun aNewDigestNeedsApproval() {
        val m = manifest(Capabilities(kv = true))

        assertEquals(needs(emptyList()), checkGrant(m, "d2", grant("d1", "kv")))
        assertEquals(needs(listOf("kv")), checkGrant(m, "d2", null))
    }

    @Test
    fun aWidenedCapabilityIsReportedInAdded() {
        val m = manifest(Capabilities(kv = true, net = listOf("api.github.com"), model = ModelTier.Code))

        assertEquals(
            needs(listOf("model:code", "net:api.github.com"), listOf("context", "model:cheap")),
            checkGrant(m, "d1", grant("d1", "kv", "model:cheap", "context")),
        )
    }

    @Test
    fun aPathProgramIsShownVerbatimAtApproval() {
        val agent = ExternalAgentDecl("cursor", "agent", listOf("acp", "--trust"), AgentMode.Acp, "CURSOR_API_KEY")
        val line = "agent:cursor agent acp --trust key=CURSOR_API_KEY"
        val m = manifest().copy(externalAgents = listOf(agent))

        assertEquals(listOf(line), capabilityList(m))
        assertEquals(GrantVerdict.Granted, checkGrant(m, "d1", grant("d1", line)))
        val npx = m.copy(externalAgents = listOf(agent.copy(command = "npx")))
        assertEquals(
            needs(listOf("agent:cursor npx acp --trust key=CURSOR_API_KEY"), listOf(line)),
            checkGrant(npx, "d1", grant("d1", line)),
        )
    }

    @Test
    fun aCloudAgentLineNamesTheHostTheKeyAndWhatLeavesTheMachine() {
        val cloud = CloudAgentDecl("bg", CloudBackend.Cursor, "CURSOR_API_KEY")
        val m = manifest().copy(cloudAgents = listOf(cloud))

        val line = capabilityList(m).single()
        for (part in listOf(
            "cloud-agent:bg cursor",
            "host=api.cursor.com",
            "key=CURSOR_API_KEY",
            "GitHub URL",
            "clones the repository and pushes a branch on its servers",
        )) {
            assertTrue(part in line, "$part missing from $line")
        }
        assertEquals(GrantVerdict.Granted, checkGrant(m, "d1", grant("d1", line)))
        val other = m.copy(cloudAgents = listOf(cloud.copy(keyEnv = "OTHER_KEY")))
        assertEquals(1, assertIs<GrantVerdict.NeedsApproval>(checkGrant(other, "d1", grant("d1", line))).added.size)
    }

    @Test
    fun aNewSubagentOrSkillNeedsApproval() {
        val m = manifest(Capabilities(kv = true))
        assertEquals(GrantVerdict.Granted, checkGrant(m, "d1", grant("d1", "kv")))

        val withAgent = m.copy(agents = listOf(AgentDecl("reviewer", "agents/reviewer.md")))
        val withSkill = m.copy(skills = listOf(SkillDecl("release-notes", "skills/release-notes")))

        assertEquals(
            needs(listOf("subagent:reviewer agents/reviewer.md")),
            checkGrant(withAgent, "d1", grant("d1", "kv")),
        )
        assertEquals(
            needs(listOf("skill:release-notes skills/release-notes")),
            checkGrant(withSkill, "d1", grant("d1", "kv")),
        )
    }

    @Test
    fun aLinkedPluginRebuildDoesNotReaskButWideningDoes() {
        val m = manifest(Capabilities(kv = true))
        val wider = manifest(Capabilities(kv = true, net = listOf("api.github.com")))

        assertEquals(GrantVerdict.Granted, checkGrant(m, "rebuilt-bytes-digest", linkedGrant("kv")))
        assertEquals(needs(listOf("net:api.github.com")), checkGrant(wider, "rebuilt-bytes-digest", linkedGrant("kv")))
        assertEquals(needs(emptyList()), checkGrant(m, "d2", grant("d1", "kv")), "an installed plugin still re-asks")
    }

    @Test
    fun uiKeysIsAnAliasOfTerminalKeys() {
        val old = manifest(Capabilities(ui = UiCaps(keys = true)))
        val new = manifest(Capabilities(terminal = TerminalCaps(keys = true)))

        assertEquals(capabilityList(old), capabilityList(new))
        assertEquals(GrantVerdict.Granted, checkGrant(new, "d1", grant("d1", "ui.keys")))
    }

    @Test
    fun desktopPartsAreTheirOwnGrantLines() {
        val m = manifest(Capabilities(desktop = DesktopCaps(inspector = true, notify = true)))

        assertEquals(listOf("desktop.inspector", "desktop.notify"), capabilityList(m))
        assertEquals(
            needs(listOf("desktop.inspector", "desktop.notify"), listOf("terminal.keys")),
            checkGrant(m, "d1", grant("d1", "terminal.keys")),
        )
        val canvas = manifest(Capabilities(desktop = DesktopCaps(inspector = true, canvas = true)))
        assertEquals(needs(listOf("desktop.canvas")), checkGrant(canvas, "d1", grant("d1", "desktop.inspector")))
    }

    @Test
    fun ideClassesAreTheirOwnGrantLinesAndReadCoversNoWrite() {
        val ide = IdeCaps(buffer = BufferAccess.Read, lsp = true, terminal = true)
        val m = manifest(Capabilities(ide = ide, terminal = TerminalCaps(keys = true)))
        assertEquals(listOf("ide.buffer.read", "ide.lsp", "ide.terminal", "terminal.keys"), capabilityList(m))

        val write = manifest(Capabilities(ide = IdeCaps(buffer = BufferAccess.Edit, git = GitAccess.Write)))
        assertEquals(
            needs(listOf("ide.buffer.edit", "ide.git.write")),
            checkGrant(write, "d1", grant("d1", "ide.buffer.read", "ide.git.read")),
        )
        val full = grant("d1", "ide.buffer.edit", "ide.buffer.read", "ide.git.read", "ide.git.write")
        assertEquals(GrantVerdict.Granted, checkGrant(write, "d1", full))
    }

    @Test
    fun aDisabledGrantNeverLoadsAndACorruptRowGrantsNothing() {
        val m = manifest(Capabilities(kv = true))

        assertEquals(GrantVerdict.Disabled, checkGrant(m, "d1", grant("d1", "kv").copy(enabled = false)))
        val corrupt = grant("d1").copy(capabilities = JsonObject(mapOf("kv" to JsonPrimitive(true))))
        assertEquals(listOf("kv"), assertIs<GrantVerdict.NeedsApproval>(checkGrant(m, "d1", corrupt)).added)
    }

    @Test
    fun aProjectGrantIsKeyedOnItsRoot() {
        assertEquals(GrantScope.User, grantScope(PluginSource.USER, null))
        assertEquals(GrantScope.Project("/repo"), grantScope(PluginSource.PROJECT, "/repo"))
        assertEquals(null, grantScope(PluginSource.PROJECT, null))
    }
}
