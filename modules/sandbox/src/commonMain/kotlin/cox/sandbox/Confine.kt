package cox.sandbox

import cox.protocol.ToolError
import cox.protocol.ToolException

// The single guard every filesystem path from the model passes through. Every file tool calls this one function:
// two slightly different confinement checks is how a sandbox escape ships.

/**
 * Confines [input], a path argument from the model, to one of [roots], and returns it resolved and absolute.
 *
 * 1. Refuses NUL, UNC and device prefixes and a drive prefix on every system; on Windows also every colon and the
 *    reserved device names.
 * 2. Expands a leading `~` to the home directory, then joins the result to [cwd].
 * 3. Normalises `.` and `..` lexically and checks containment: a cheap refusal of a plain `..` escape. A root
 *    counts both as given and canonical, so an already canonical path under a symlinked root is not refused here.
 * 4. Canonicalises the deepest existing ancestor of the joined path, still not normalised, and re-checks against the
 *    canonical roots. This is the check that matters: resolving the raw path lets the filesystem decide what `..`
 *    means after a symlink (`link/../x` where `link` points outside every root), which a lexical check cannot.
 *
 * A missing leaf inside an existing confined directory is allowed, because a write targets a path that does not exist
 * yet; the root itself is allowed. Fails with [ToolError.Confined], or [ToolError.Io] when the home directory is unset
 * or the existing ancestor cannot be canonicalised.
 */
public fun confine(
    probe: PathProbe,
    roots: List<String>,
    cwd: String,
    input: String,
): String {
    val style = probe.style
    rejectUnsafeSyntax(style, input, roots)
    val joined = style.join(cwd, expandTilde(probe, input))
    val canonicalRoots = canonicalRoots(probe, roots)
    val lexical = style.lexicallyNormalize(joined)
    requireUnder(style, lexical, roots.map { style.lexicallyNormalize(it) } + canonicalRoots, roots)
    val resolved = resolveThroughAncestor(probe, joined)
    requireUnder(style, resolved, canonicalRoots, roots)
    return resolved
}

/** The roots as containment checks compare them; shared so a check after an open cannot drift from [confine]. */
internal fun canonicalRoots(
    probe: PathProbe,
    roots: List<String>,
): List<String> = roots.map { probe.canonicalize(it) ?: probe.style.lexicallyNormalize(it) }

/**
 * Requires [real], the real path of something already opened, to lie inside the canonical [roots], or fails with
 * [ToolError.Confined]. The platform's descriptor checks call it with the path the kernel reports, so they refuse
 * exactly what [confine] refuses.
 */
public fun checkInsideRoots(
    probe: PathProbe,
    real: String,
    roots: List<String>,
) {
    requireUnder(probe.style, real, canonicalRoots(probe, roots), roots)
}

/** Refuses [path] unless it lies under one of [accepted]; the error names the closest of the configured [roots]. */
private fun requireUnder(
    style: PathStyle,
    path: String,
    accepted: List<String>,
    roots: List<String>,
) {
    if (accepted.none { style.startsWith(path, it) }) throw ToolException(confined(style, path, roots))
}

/** The canonical deepest existing ancestor of [joined] with the rest of it re-appended and normalised. */
private fun resolveThroughAncestor(
    probe: PathProbe,
    joined: String,
): String {
    val style = probe.style
    val (existing, tail) = deepestExistingAncestor(probe, joined)
    val ancestor = probe.canonicalize(existing) ?: throw ToolException(ToolError.Io)
    return style.lexicallyNormalize(tail.fold(ancestor) { path, part -> style.join(path, part) })
}

/** `~` alone or `~/rest` becomes the home directory; anything else is left for the caller to join to cwd. */
private fun expandTilde(
    probe: PathProbe,
    input: String,
): String {
    if (input != "~" && !input.startsWith("~/")) return input
    val home = probe.home() ?: throw ToolException(ToolError.Io)
    val rest = input.removePrefix("~").removePrefix("/")
    return if (rest.isEmpty()) home else probe.style.join(home, rest)
}

/**
 * The first ancestor of [path] that exists, and the components after it. [path] is deliberately not normalised
 * first, so an existing prefix that is a symlink is resolved by the filesystem before any `..` after it is applied.
 * When nothing exists, not even the root, the first component is returned so canonicalising still has a try.
 */
internal fun deepestExistingAncestor(
    probe: PathProbe,
    path: String,
): Pair<String, List<String>> {
    val style = probe.style
    val parts = style.components(path)
    val keep = (parts.size downTo 1).firstOrNull { probe.exists(style.render(parts.subList(0, it))) } ?: 1
    return style.render(parts.take(keep)) to parts.drop(keep)
}

/**
 * The refusal of [path]: a [ToolError.Confined] naming the root that shares the longest prefix with it, the last one
 * on a tie, so every refusal of the same path reads the same whichever check made it.
 */
public fun confined(
    style: PathStyle,
    path: String,
    roots: List<String>,
): ToolError {
    var best: String? = null
    var bestLength = -1
    for (root in roots) {
        val length = style.commonPrefixLength(root, path)
        if (length >= bestLength) {
            best = root
            bestLength = length
        }
    }
    return ToolError.Confined(path, best ?: ROOT)
}
