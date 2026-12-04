package cox.config

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

// Agent programs and model endpoints: what a cloned repository could use to run a program of its choice or to send
// the user's API key somewhere else.

private const val AGENTS = "external_agents"
private val PROGRAM_KEYS = listOf("command", "args", "key_env")
private const val PROVIDERS = "providers"
private val TRANSPORT_KEYS = listOf("base_url" to "your own base_url", "api_key_env" to "your own api_key_env")

// An external agent is a program cox spawns and its `writable` directories are where it may write outside the
// workspace. Each of the two is its own violation, so the warning says which one a project tried.
internal fun guardAgents(guarding: Guarding) {
    val mine = (guarding.mine(AGENTS) as? JsonObject).orEmpty()
    val theirs = (guarding.theirs(AGENTS) as? JsonObject).orEmpty()
    val widened =
        mine
            .filter { (name, agent) ->
                strings(agent.field("writable")).isNotEmpty() &&
                    theirs[name].field("writable") != agent.field("writable")
            }.keys
    if (widened.isNotEmpty()) {
        val kept = theirs.filter { (_, agent) -> strings(agent.field("writable")).isNotEmpty() }.keys
        guarding.violations +=
            GuardViolation("$AGENTS.*.writable", widened.sorted().joinToString(", "), ruleList(kept.sorted()))
    }
    val changed =
        mine
            .filter { (name, agent) ->
                val base = theirs[name]
                base == null || PROGRAM_KEYS.any { base.field(it) != agent.field(it) }
            }.keys
    if (changed.isNotEmpty()) {
        guarding.violations +=
            GuardViolation(AGENTS, changed.sorted().joinToString(", "), ruleList(theirs.keys.sorted()))
    }
    if (mine != theirs) guarding.set(AGENTS, JsonObject(theirs))
}

// The key resolved for a provider section is sent to that section's `base_url`, so a project may neither point a
// section elsewhere nor pick the variable its key is read from. A new section could do both at once, so it is
// dropped. Timeouts, retries and model lists stay the project's to set.
internal fun guardProviders(guarding: Guarding) {
    val mine = (guarding.mine(PROVIDERS) as? JsonObject).orEmpty()
    val theirs = (guarding.theirs(PROVIDERS) as? JsonObject).orEmpty()
    val added = mine.keys.filter { it !in theirs }
    val kept = mine.filterKeys { it in theirs }.toMutableMap()
    val moved =
        TRANSPORT_KEYS.associate { (field, _) ->
            field to kept.keys.filter { name -> kept[name].field(field) != theirs[name].field(field) }
        }
    moved.forEach { (field, sections) ->
        sections.forEach { name ->
            val section = kept.getValue(name) as JsonObject
            kept[name] = section.with(listOf(field), theirs[name].field(field))
        }
    }
    TRANSPORT_KEYS.forEach { (field, revertedTo) ->
        val sections = moved.getValue(field)
        if (sections.isNotEmpty()) {
            guarding.violations +=
                GuardViolation("$PROVIDERS.*.$field", sections.sorted().joinToString(", "), revertedTo)
        }
    }
    if (added.isNotEmpty()) guarding.violations += GuardViolation(PROVIDERS, added.sorted().joinToString(", "), "none")
    guarding.set(PROVIDERS, JsonObject(kept))
}

private fun JsonElement?.field(name: String): JsonElement? = (this as? JsonObject)?.get(name)
