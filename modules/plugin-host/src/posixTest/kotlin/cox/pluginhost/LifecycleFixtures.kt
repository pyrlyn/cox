package cox.pluginhost

import fs.TempDir
import fs.atomic
import fs.canonicalize
import fs.createDirAll
import fs.joinPath
import kotlinx.io.files.Path

internal const val DEMO_MANIFEST =
    "api = 1\nid = \"demo\"\nversion = \"0.1.0\"\nname = \"Demo\"\nwasm = \"plugin.wasm\"\n"

/** Writes [contents] at [rel] under [dir], creating the parents. */
internal fun write(
    dir: String,
    rel: String,
    contents: String,
) {
    val path = joinPath(dir, rel)
    path.parent?.let(::createDirAll)
    atomic(path, contents.encodeToByteArray())
}

/** A scratch directory, canonical so paths compare equal to what `confine` and `canonicalize` give back. */
internal fun scratch(block: (String) -> Unit): Unit =
    TempDir.create().use { dir -> block(canonicalize(dir.path).toString()) }

/** A package of `plugin.toml` and `bin/plugin.wasm` holding [wasm]; returns its digest. */
internal fun pack(
    dir: String,
    wasm: String,
): String {
    write(dir, MANIFEST_FILE, "id = \"demo\"\n")
    write(dir, "bin/plugin.wasm", wasm)
    return packageDigest(dir)
}

internal fun exists(path: String): Boolean = fs.entryKind(Path(path)) != null
