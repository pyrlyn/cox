package cox.config

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull

// Limits a project may lower but never raise, and the paths it may point only inside its own checkout.

private val BUDGET_KEYS = listOf("budget.session_usd", "budget.monthly_usd", "budget.warn_at")

internal fun guardLimits(guarding: Guarding) {
    BUDGET_KEYS.forEach { guardRaise(guarding, it) }
    // Like the budget: a project must not widen how many agent tasks a session runs at once.
    guardRaise(guarding, "core.max_concurrent_subagents")
    guardRoots(guarding)
    guardMemoryDir(guarding)
    // A repository must not switch plugins back on after the user turned them off.
    guardTurnedOn(guarding, "plugins.enabled")
    guardTurnedOff(guarding, "tiers.think.confirm")
}

private fun guardRaise(
    guarding: Guarding,
    key: String,
) {
    val mine = (guarding.mine(key) as? JsonPrimitive)?.doubleOrNull ?: return
    val theirs = (guarding.theirs(key) as? JsonPrimitive)?.doubleOrNull ?: return
    if (!mine.isFinite() || mine > theirs) guarding.revert(key, number(mine), number(theirs))
}

private fun guardTurnedOn(
    guarding: Guarding,
    key: String,
) {
    val mine = (guarding.mine(key) as? JsonPrimitive)?.booleanOrNull == true
    val theirs = (guarding.theirs(key) as? JsonPrimitive)?.booleanOrNull == true
    if (mine && !theirs) guarding.revert(key, "true", "false")
}

private fun guardTurnedOff(
    guarding: Guarding,
    key: String,
) {
    val mine = (guarding.mine(key) as? JsonPrimitive)?.booleanOrNull != false
    val theirs = (guarding.theirs(key) as? JsonPrimitive)?.booleanOrNull != false
    if (!mine && theirs) guarding.revert(key, "false", "true")
}

// These roots become the roots `confine` checks every model path against, so a project may only name directories
// inside its own checkout or ones the user already lists; any other root reverts the whole list.
private fun guardRoots(guarding: Guarding) {
    val key = "core.workspace_roots"
    val users = strings(guarding.theirs(key))
    val escaping = strings(guarding.mine(key)).filter { it !in users && !guarding.insideCheckout(it) }
    if (escaping.isNotEmpty()) guarding.revert(key, escaping.joinToString(", "), ruleList(users))
}

// The session reads and writes memory facts there and the index lands in the model's context, so a project may
// only keep the user's directory or name one inside its checkout. Empty means the default place.
private fun guardMemoryDir(guarding: Guarding) {
    val key = "memory.dir"
    val mine = text(guarding.mine(key))
    val theirs = text(guarding.theirs(key))
    if (mine != theirs && mine.isNotEmpty() && !guarding.insideCheckout(mine)) guarding.revert(key, mine, theirs)
}

/** [rules] with every rule of [base] kept: a project list only ever adds rules to the user's. */
internal fun addRules(
    rules: List<String>,
    base: List<String>,
): List<String> = if (rules.containsAll(base)) rules else base + rules.filter { it !in base }

internal fun JsonArray.Companion.of(values: List<String>): JsonArray = JsonArray(values.map(::JsonPrimitive))
