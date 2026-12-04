package cox.config

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * The project guard list. [full] is the tree with the project layer, [base] the same layers without it; a key a
 * repository may not choose or widen is put back to its [base] value and reported. [insideCheckout] says whether
 * an absolute path lies inside the checkout the project layer came from, by its canonical path, so a symbolic
 * link inside the checkout that points out of it does not pass.
 */
internal class Guarding(
    var full: JsonObject,
    val base: JsonObject,
    val insideCheckout: (String) -> Boolean,
) {
    val violations: MutableList<GuardViolation> = mutableListOf()

    fun mine(key: String): JsonElement? = full.at(dotted(key))

    fun theirs(key: String): JsonElement? = base.at(dotted(key))

    /** Puts [key] back to its value without the project and records why. */
    fun revert(
        key: String,
        projectValue: String,
        revertedTo: String,
        path: String = key,
    ) {
        violations += GuardViolation(key, projectValue, revertedTo)
        full = full.with(dotted(path), theirs(path))
    }

    /** Reverts [key] whole when the project changed it at all. */
    fun revertChanged(
        key: String,
        projectValue: () -> String,
        revertedTo: () -> String,
    ) {
        if (mine(key) != theirs(key)) revert(key, projectValue(), revertedTo())
    }

    fun set(
        key: String,
        value: JsonElement,
    ) {
        full = full.with(dotted(key), value)
    }
}

/** The project's tree with every guard applied, and what was reverted. */
internal fun applyProjectGuards(
    full: JsonObject,
    base: JsonObject,
    insideCheckout: (String) -> Boolean,
): Pair<JsonObject, List<GuardViolation>> {
    val guarding = Guarding(full, base, insideCheckout)
    guardLimits(guarding)
    guardPermissions(guarding)
    guardPrograms(guarding)
    guardAgents(guarding)
    guardProviders(guarding)
    return guarding.full to guarding.violations
}

/** A list as one line of a violation, `none` when empty. */
internal fun ruleList(rules: List<String>): String = if (rules.isEmpty()) "none" else rules.joinToString(", ")

internal fun strings(value: JsonElement?): List<String> =
    (value as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content }.orEmpty()

internal fun text(value: JsonElement?): String = (value as? JsonPrimitive)?.content.orEmpty()

internal fun names(value: JsonElement?): List<String> = (value as? JsonObject)?.keys?.toList().orEmpty()

/** A number as Rust prints it: no `.0` on a whole value, which is how the archive's warnings read. */
internal fun number(value: Double): String = if (value % 1.0 == 0.0) value.toLong().toString() else value.toString()
