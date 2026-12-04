package cox.target

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * The command that lists [kind]'s running targets, not yet started; `null` for ssh, which has nothing to list. The
 * environment is scrubbed as for a connection.
 */
public fun listing(
    kind: Kind,
    launcher: String,
    host: Host,
): LaunchCommand? {
    val args =
        when (kind) {
            Kind.Ssh -> return null
            Kind.Docker -> listOf("ps", "--format", "{{json .}}")
            Kind.Lima, Kind.Colima -> listOf("list", "--json")
        }
    return LaunchCommand(launcher, args, scrubbedEnv(kind, host))
}

/**
 * The running targets in [output], which is one JSON object per line (what all three tools print) or one JSON array.
 * Output is another program's text, so a line that is not JSON, a stopped VM and a name a launcher could misread are
 * skipped, and anything unreadable lists nothing.
 */
public fun parseListing(
    kind: Kind,
    output: String,
): List<Target> {
    val found =
        output
            .lineSequence()
            .mapNotNull { parseLine(it.trim()) }
            .flatMap { if (it is JsonArray) it.asSequence() else sequenceOf(it) }
            .mapNotNull { target(kind, it) }
            .toList()
    // Only neighbours: the archive collapsed repeated lines and nothing else.
    return found.filterIndexed { index, item -> index == 0 || found[index - 1] != item }
}

private fun parseLine(line: String): JsonElement? =
    try {
        Json.parseToJsonElement(line)
    } catch (_: SerializationException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

private fun target(
    kind: Kind,
    element: JsonElement,
): Target? {
    val name = (element as? JsonObject)?.let { listedName(kind, it) }?.takeIf(::isSafeName) ?: return null
    return when (kind) {
        Kind.Docker -> Target.Docker(name)
        Kind.Lima -> Target.Lima(name)
        Kind.Colima -> Target.Colima(name)
        Kind.Ssh -> null
    }
}

private fun listedName(
    kind: Kind,
    fields: JsonObject,
): String? =
    when (kind) {
        // `docker ps` already lists running containers only; a container with several names prints them comma-joined.
        Kind.Docker -> {
            fields.string("Names")?.substringBefore(',')
        }

        Kind.Lima, Kind.Colima -> {
            if (fields.string("status")?.let(::isRunning) == true) fields.string("name") else null
        }

        Kind.Ssh -> {
            null
        }
    }

private fun JsonObject.string(key: String): String? = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content

private fun isSafeName(name: String): Boolean =
    try {
        checkName(name)
        true
    } catch (_: TargetException.BadName) {
        false
    }

// ASCII only, like the tools' own spelling: Unicode case folding would also accept a dotless i in "running".
private fun isRunning(status: String): Boolean =
    status.length == RUNNING.length && status.indices.all { lowerAscii(status[it]) == RUNNING[it] }

private const val RUNNING = "running"

private fun lowerAscii(char: Char): Char = if (char in 'A'..'Z') char + ('a' - 'A') else char
