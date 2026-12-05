package cox.pluginhost

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

// What a grant records about where a package came from, so `update` can fetch it again (the archive's `source`).

/** The grant source of an archive install: what `update` fetches again. */
public fun recordOf(source: InstallSource.Archive): JsonObject =
    JsonObject(
        mapOf(
            "kind" to JsonPrimitive("url"),
            "url" to JsonPrimitive(source.url),
            "sha256" to JsonPrimitive(source.sha256),
        ),
    )

/** The grant source of a git install: the revision asked for and the commit it resolved to. */
public fun recordOf(
    source: InstallSource.Git,
    commit: String,
): JsonObject =
    JsonObject(
        mapOf(
            "kind" to JsonPrimitive("git"),
            "url" to JsonPrimitive(source.url),
            "rev" to JsonPrimitive(source.rev),
            "commit" to JsonPrimitive(commit),
            "path" to JsonPrimitive(source.path),
        ),
    )

/**
 * The source a grant recorded, checked again like a new install: a row in the store is data, and a URL or revision
 * that no longer passes is refused rather than fetched. Null when [recorded] names no kind `update` knows.
 */
public fun sourceFromRecord(recorded: JsonElement?): InstallSource? {
    val record = recorded as? JsonObject ?: return null

    fun field(key: String): String =
        (record[key] as? JsonPrimitive)?.contentOrNull
            ?: refuse("the recorded source has no $key; reinstall it")
    return when ((record["kind"] as? JsonPrimitive)?.contentOrNull) {
        "path" -> InstallSource.Folder(field("path"))
        "url" -> checkedArchive(field("url"), field("sha256"))
        "git" -> checkedGit(field("url"), field("rev"), field("path"))
        else -> null
    }
}
