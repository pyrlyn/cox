package cox.sandbox

import cox.protocol.SandboxMode
import cox.protocol.SandboxPolicy
import cox.protocol.ToolError
import cox.protocol.ToolException
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

fun assertConfined(
    message: String? = null,
    block: () -> Unit,
): ToolError.Confined = assertIs<ToolError.Confined>(assertFailsWith<ToolException>(message) { block() }.error, message)

fun policy(
    mode: SandboxMode,
    network: Boolean = false,
    writable: List<String> = emptyList(),
    readonly: List<String> = emptyList(),
): SandboxPolicy = SandboxPolicy(mode, network, writable, readonly)
