package cox.render

import cox.patch.unifiedDiff
import cox.protocol.Diff

/**
 * An edit not made yet, [old] to [new] in the file at [path], as the diff its card will carry once it is made, so
 * the approval modal shows what allowing it writes. Line numbers count from the snippet: a surface never reads the
 * file to place it.
 */
public fun proposedDiff(
    path: String,
    old: String,
    new: String,
): Diff = Diff(path, unifiedDiff(old, new, path, path))
