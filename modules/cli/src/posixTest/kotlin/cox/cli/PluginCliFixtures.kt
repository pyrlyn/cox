package cox.cli

import fs.joinPath
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.toKString
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.readString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import platform.posix.getenv
import kotlin.test.assertEquals

// What the `cox plugin` tests share: a package on disk, a line run, and the parts of `list --json` they read.

/** The committed fixture plugin [id], built from the archive's sources, as the build hands its folder in. */
@OptIn(ExperimentalForeignApi::class)
internal fun pluginFixture(id: String): String =
    joinPath(getenv(FIXTURES)?.toKString() ?: error("$FIXTURES is not set"), id).toString()

private const val FIXTURES = "COX_PLUGIN_FIXTURES"

internal fun manifest(id: String) =
    "api = 1\nid = \"$id\"\nversion = \"0.1.0\"\nname = \"Demo\"\nwasm = \"plugin.wasm\"\n"

internal fun Scratch.writePlugin(
    dir: Path,
    id: String,
) {
    write(Path(dir, "plugin.toml"), manifest(id))
    write(Path(dir, "plugin.wasm"), "dummy wasm bytes")
}

internal fun Scratch.plugin(vararg arguments: String): Ran = cox(listOf("plugin") + arguments)

internal fun Scratch.listJson(): JsonObject =
    Json.parseToJsonElement(plugin("list", "--json").out.joinToString("\n")).jsonObject

internal fun JsonObject.row(at: Int = 0): JsonObject = getValue("plugins").jsonArray[at].jsonObject

internal fun JsonObject.text(key: String): String = getValue(key).jsonPrimitive.content

internal fun Scratch.current(id: String = "demo"): String =
    SystemFileSystem.source(Path(home, "plugins", id, "current")).buffered().use { it.readString() }

/** A source directory under the scratch root, outside the home and the working folder. */
internal fun Scratch.source(name: String): Path = Path(home.parent!!, name)

internal fun Scratch.installed(
    id: String = "demo",
    src: Path = source("src-$id"),
): String {
    writePlugin(src, id)
    assertEquals(EXIT_OK, plugin("install", src.toString(), "--yes").exit)
    return current(id)
}

internal fun Scratch.repository(): Path = Path(cwd, ".git").also { SystemFileSystem.createDirectories(it) }
