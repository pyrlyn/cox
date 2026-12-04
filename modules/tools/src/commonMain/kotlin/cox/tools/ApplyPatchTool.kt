package cox.tools

import cox.patch.Change
import cox.patch.Patch
import cox.patch.V4a
import cox.patch.unifiedDiff
import cox.protocol.Concurrency
import cox.protocol.Diff
import cox.protocol.Risk
import cox.protocol.Tool
import cox.protocol.ToolCx
import cox.protocol.ToolError
import cox.protocol.ToolException
import cox.protocol.ToolOutput
import cox.protocol.ToolSpec
import cox.protocol.denied
import cox.protocol.strField
import cox.protocol.stringOrNull
import cox.sandbox.ConfinedFiles
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

private const val NAME = "apply_patch"
private const val PATCH = "patch"

/** Past this many deletions a patch stops being an edit and becomes a way to lose work, so the engine asks. */
private const val DESTRUCTIVE_DELETES = 5

private const val DESCRIPTION =
    "Apply a V4A patch. `patch` is a `*** Begin Patch` … `*** End " +
        "Patch` document containing `*** Add File: p` (with `+` lines), `*** " +
        "Delete File: p`, and `*** Update File: p` (optionally followed by `*** " +
        "Move to: q`) with `@@ context` hunks whose lines start with a space, " +
        "`-` or `+`, and may end with `*** End of File`. Hunks are matched " +
        "exactly first, then ignoring trailing whitespace, then ignoring all " +
        "whitespace; a hunk that matches nowhere or in more than one place " +
        "fails the whole patch and nothing is written. Errors: `invalid patch " +
        "at line N: <why>`, `denied: hunk N <why>`, `not found` (an updated or " +
        "deleted file does not exist), `io error`."

private fun inputSchema(): JsonObject =
    buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject(PATCH) {
                put("type", "string")
                put("description", "The V4A patch document.")
            }
        }
        putJsonArray("required") { add(PATCH) }
    }

/**
 * `apply_patch`: Codex's V4A grammar as a tool. The engine in `:patch` parses and stages without touching a file;
 * this is where the paths are confined, the files read, what is lost archived, and the result written all or nothing.
 */
public class ApplyPatchTool(
    private val files: ConfinedFiles,
) : Tool {
    override val spec: ToolSpec =
        ToolSpec(
            name = NAME,
            description = DESCRIPTION,
            inputSchema = inputSchema(),
            deferred = false,
            risk = Risk.WRITE,
            concurrency = Concurrency.EXCLUSIVE,
        )

    /**
     * A patch that removes more than [DESTRUCTIVE_DELETES] files is rated destructive. One that does not parse keeps
     * the default: the call refuses it before it can do anything, and a risk guessed from text without a grammar
     * would be worse than none.
     */
    override fun risk(input: JsonElement): Risk =
        if ((parsed(input)?.deletes ?: 0) > DESTRUCTIVE_DELETES) Risk.DESTRUCTIVE else spec.risk

    /** Every path the patch writes; a patch that does not parse cannot say. */
    override fun touches(input: JsonElement): List<String>? = parsed(input)?.touchedPaths

    override fun subject(input: JsonElement): String = parsed(input)?.ops?.joinToString(", ") { it.path }.orEmpty()

    override suspend fun call(
        input: JsonElement,
        cx: ToolCx,
    ): ToolOutput {
        val patch = V4a.parse(input.strField(PATCH))
        val workspace = cx.workspace
        // Every path is confined before a single hunk is resolved, so a patch that escapes is refused whole.
        val resolved = patch.touchedPaths.associateWith { files.confine(workspace.writableRoots, workspace.cwd, it) }
        return applyAt(patch, resolved, cx)
    }

    // Everything after the path check, apart from it so a test can swap a path for a symlink between the two.
    internal suspend fun applyAt(
        patch: Patch,
        resolved: Map<String, String>,
        cx: ToolCx,
    ): ToolOutput {
        val changes = V4a.stage(patch, current(patch, resolved, cx.workspace.writableRoots))
        val rewrites =
            changes.flatMap { change ->
                val target = resolved[change.path] ?: throw ToolException(ToolError.Io)
                val source = change.from?.let { resolved[it] ?: throw ToolException(ToolError.Io) }
                // A move is a write to the new path and a removal of the old one.
                if (source == null) {
                    listOf(Rewrite(target, change.before, change.after))
                } else {
                    listOf(Rewrite(target, null, change.after), Rewrite(source, change.before, null))
                }
            }
        refuseRepeated(rewrites)
        files.rewriteAll(NAME, rewrites.map { withWhatItReplaces(it, cx.workspace.writableRoots) }, cx)
        return ToolOutput(
            text = changes.joinToString("\n") { it.summary() },
            isError = false,
            diff = changes.firstOrNull()?.let { Diff(it.path, changes.joinToString("") { c -> c.diff() }) },
        )
    }

    // The engine tells files apart by the path as written. Two spellings of one file, or a move onto a file another
    // op changes, would be written twice with the last write winning, so they are told apart here by where they lead.
    private fun refuseRepeated(rewrites: List<Rewrite>) {
        val seen = HashSet<String>()
        rewrites.firstOrNull { !seen.add(it.path) }?.let { throw denied("patch touches ${it.path} twice") }
    }

    // A path the engine takes for new may hold a file all the same: the target of a move, or a file that is not text
    // and so read as absent. The first is replaced like any other file, archived and put back on failure; the second
    // is refused, because nothing here can keep what it held.
    private suspend fun withWhatItReplaces(
        rewrite: Rewrite,
        roots: List<String>,
    ): Rewrite {
        val held = if (rewrite.before == null && rewrite.after != null) heldAt(roots, rewrite.path) else null
        return if (held == null) {
            rewrite
        } else {
            Rewrite(rewrite.path, held.utf8OrNull() ?: throw ToolException(ToolError.Binary), rewrite.after)
        }
    }

    private suspend fun heldAt(
        roots: List<String>,
        path: String,
    ): ByteArray? =
        try {
            files.read(roots, path)
        } catch (failure: ToolException) {
            if (failure.error is ToolError.Confined) throw failure
            // Nothing readable is there: a new file, or something the write itself refuses.
            null
        }

    /**
     * What every file the patch reads holds now. A file that is missing or is not text reads as absent, as the
     * engine expects; a path that now leads outside the roots was swapped after the check and fails the call.
     */
    private suspend fun current(
        patch: Patch,
        resolved: Map<String, String>,
        roots: List<String>,
    ): Map<String, String> {
        val out = HashMap<String, String>()
        for (path in patch.ops.map { it.path }) {
            val full = resolved[path] ?: continue
            try {
                files.read(roots, full).utf8OrNull()?.let { out[path] = it }
            } catch (failure: ToolException) {
                if (failure.error is ToolError.Confined) throw failure
            }
        }
        return out
    }
}

private fun parsed(input: JsonElement): Patch? =
    input.stringOrNull(PATCH)?.let {
        try {
            V4a.parse(it)
        } catch (_: ToolException) {
            null
        }
    }

private fun Change.summary(): String = from?.let { "${status.code} $it -> $path" } ?: "${status.code} $path"

private fun Change.diff(): String = unifiedDiff(before.orEmpty(), after.orEmpty(), from ?: path, path)
