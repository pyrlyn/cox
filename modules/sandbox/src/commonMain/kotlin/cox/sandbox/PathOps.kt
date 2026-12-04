package cox.sandbox

/** Component-wise prefix test: `/ws2` does not start with `/ws`. Windows folds ASCII case, drive letter included. */
public fun PathStyle.startsWith(
    path: String,
    root: String,
): Boolean {
    val pathParts = components(path)
    val rootParts = components(root)
    return rootParts.size <= pathParts.size &&
        rootParts.indices.all { sameComponent(pathParts[it], rootParts[it]) }
}

private fun PathStyle.sameComponent(
    a: String,
    b: String,
): Boolean = if (this == PathStyle.WINDOWS) a.equalsIgnoringAsciiCase(b) else a == b

/** Equality as Rust's `PathBuf ==` has it: by components, so `/ws/` is `/ws`, and exact in case. */
internal fun PathStyle.samePath(
    a: String,
    b: String,
): Boolean = components(a) == components(b)

/** [child] appended to [base]: an absolute [child] replaces [base]; a rooted Windows child keeps only the drive. */
public fun PathStyle.join(
    base: String,
    child: String,
): String {
    val childParts = components(child)
    val baseParts = components(base)
    return when {
        childParts.isNotEmpty() && isDrive(childParts[0]) -> {
            child
        }

        child.isNotEmpty() && isSeparator(child[0]) -> {
            if (baseParts.isNotEmpty() && isDrive(baseParts[0])) baseParts[0] + child else child
        }

        base.isEmpty() || isSeparator(base.last()) -> {
            base + child
        }

        else -> {
            "$base/$child"
        }
    }
}

/** The directory holding [path]: null once only the drive and root are left. */
public fun PathStyle.parent(path: String): String? {
    val parts = components(path)
    return if (parts.size <= rootLength(parts)) null else render(parts.dropLast(1))
}

/** The last name of [path], or null when the path ends in `..` or has no name. */
public fun PathStyle.fileName(path: String): String? {
    val parts = components(path)
    return parts.lastOrNull()?.takeIf { parts.size > rootLength(parts) && it != PARENT && it != CURRENT }
}

/** Whether [path] has a root, so joining it to a directory would not change it. */
public fun PathStyle.isAbsolute(path: String): Boolean {
    val parts = components(path)
    val root = rootLength(parts)
    return root > 0 && parts[root - 1] == ROOT
}

/**
 * Collapses `.` and `..` without touching the filesystem. A `..` at the root is dropped, so a chain longer than the
 * path clamps at `/` instead of underflowing, as `realpath(3)` does above the root.
 */
public fun PathStyle.lexicallyNormalize(path: String): String {
    val parts = components(path)
    val root = rootLength(parts)
    val out = parts.take(root).toMutableList()
    for (part in parts.drop(root)) {
        when (part) {
            CURRENT -> {}

            PARENT -> {
                if (out.size > root) out.removeAt(out.lastIndex)
            }

            else -> {
                out += part
            }
        }
    }
    return render(out)
}

/** How many leading components two paths share exactly; it picks the root an error names. */
internal fun PathStyle.commonPrefixLength(
    a: String,
    b: String,
): Int = components(a).zip(components(b)).takeWhile { (x, y) -> x == y }.size
