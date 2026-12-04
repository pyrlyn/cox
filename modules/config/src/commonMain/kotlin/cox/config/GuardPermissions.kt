package cox.config

import cox.protocol.ApprovalPolicy
import cox.protocol.PermissionMode
import cox.protocol.SandboxMode
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

// What runs unasked and where a command may reach: a project may keep or tighten the user's choice, never loosen it.

internal fun guardPermissions(guarding: Guarding) {
    // `auto` lets writes run unasked, so it is as much a cloned-repository risk as `bypass`.
    guardOrdered(guarding, "permissions.mode", PermissionMode.serializer()) { it.breadth() }
    // `on-failure` runs a confined command unasked.
    guardOrdered(guarding, "permissions.approval", ApprovalPolicy.serializer()) { it.looseness() }
    guardRules(guarding)
    guardSandbox(guarding)
}

private fun <T> guardOrdered(
    guarding: Guarding,
    key: String,
    serializer: KSerializer<T>,
    rank: (T) -> Int,
) {
    val mine = guarding.mine(key) ?: return
    val theirs = guarding.theirs(key) ?: return
    if (rank(decodeValue(serializer, mine)) > rank(decodeValue(serializer, theirs))) {
        guarding.revert(key, text(mine), text(theirs))
    }
}

// figment replaces an array whole, so without this a cloned repository's `deny = []` would drop the default deny
// and its `allow = ["Bash"]` would run every command unasked. Its `allow` never counts and is reported; its `deny`
// and `ask` only add rules, which is nothing to report.
private fun guardRules(guarding: Guarding) {
    val allow = "permissions.allow"
    if (guarding.mine(allow) != guarding.theirs(allow)) {
        guarding.revert(allow, ruleList(strings(guarding.mine(allow))), ruleList(strings(guarding.theirs(allow))))
    }
    listOf("permissions.deny", "permissions.ask").forEach { key ->
        val rules = addRules(strings(guarding.mine(key)), strings(guarding.theirs(key)))
        guarding.set(key, JsonArray.of(rules))
    }
}

// Network access and extra writable roots are what the sandbox withholds from a command a repository chose.
private fun guardSandbox(guarding: Guarding) {
    val mode = "sandbox.mode"
    val full = sandboxMode(SandboxMode.DANGER_FULL_ACCESS)
    if (guarding.mine(mode) == full && guarding.theirs(mode) != full) {
        guarding.revert(mode, text(full), text(guarding.theirs(mode)))
    }
    val network = "sandbox.network"
    if (text(guarding.mine(network)) == "true" && text(guarding.theirs(network)) != "true") {
        guarding.revert(network, "true", "false")
    }
    val writable = "sandbox.writable"
    val users = strings(guarding.theirs(writable))
    val (kept, added) = strings(guarding.mine(writable)).partition { it in users }
    if (added.isNotEmpty()) {
        guarding.violations += GuardViolation(writable, ruleList(added), ruleList(kept))
        guarding.set(writable, JsonArray.of(kept))
    }
}

private fun sandboxMode(mode: SandboxMode): JsonElement = Json.encodeToJsonElement(SandboxMode.serializer(), mode)

private fun <T> decodeValue(
    serializer: KSerializer<T>,
    value: JsonElement,
): T = Json.decodeFromJsonElement(serializer, value as JsonPrimitive)
