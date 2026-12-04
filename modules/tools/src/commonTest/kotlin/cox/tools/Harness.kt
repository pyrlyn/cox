package cox.tools

import cox.protocol.Archive
import cox.protocol.ArchiveId
import cox.protocol.ArchivePut
import cox.protocol.CallId
import cox.protocol.Relay
import cox.protocol.SessionId
import cox.protocol.StoreError
import cox.protocol.StoreException
import cox.protocol.Tool
import cox.protocol.ToolCx
import cox.protocol.ToolError
import cox.protocol.ToolException
import cox.protocol.ToolOutput
import cox.protocol.Workspace
import kotlinx.serialization.json.JsonElement
import kotlin.test.fail

internal fun testCx(
    archive: Archive = MapArchive(),
    workspace: Workspace = Workspace(cwd = "/tmp", roots = listOf("/tmp")),
    relay: Relay? = null,
): ToolCx =
    ToolCx(
        session = SessionId.new(),
        call = CallId.new(),
        workspace = workspace,
        archive = archive,
        output = {},
        relay = relay,
    )

/** The failure [input] makes this tool throw; the test fails if the call succeeds. */
internal suspend fun Tool.failure(
    input: JsonElement,
    cx: ToolCx = testCx(),
): ToolError =
    try {
        call(input, cx)
        fail("expected the call to fail")
    } catch (failure: ToolException) {
        failure.error
    }

internal suspend fun Tool.output(
    input: JsonElement,
    cx: ToolCx = testCx(),
): ToolOutput = call(input, cx)
