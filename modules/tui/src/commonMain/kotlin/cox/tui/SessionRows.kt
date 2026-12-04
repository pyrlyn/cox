package cox.tui

import cox.protocol.formatUsd

/**
 * How a session [depth] levels below a root is indented: nothing for a root, `└ ` under its parent, two more spaces
 * per further level. `cox sessions` indents its id column the same way.
 */
public fun treePrefix(depth: Int): String = if (depth <= 0) "" else "  ".repeat(depth - 1) + "└ "

/** The `/sessions` picker's header: the project's totals, so the list names what it cost. */
public fun projectHeader(
    slug: String,
    sessions: Long,
    costUsd: Double,
): String = "this project $slug · $sessions sessions · \$${formatUsd(costUsd)}"

/** One `/resume` row: title (or `untitled`), folder, coarse age and cost; a fork or handoff sits under its parent. */
public fun sessionEntry(
    depth: Int,
    title: String?,
    cwd: String,
    age: String,
    costUsd: Double,
): String = "${treePrefix(depth)}${title ?: "untitled"} · $cwd · $age · \$${formatUsd(costUsd)}"
