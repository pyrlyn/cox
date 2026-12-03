package cox.sandbox

import cox.protocol.SandboxMode
import cox.protocol.SandboxPolicy

// The one policy-to-paths translation every backend shares, so Seatbelt, bubblewrap and Landlock cannot disagree
// about what a command may write.

/** The shared temp root that `workspace-write` opens beside the temp directory, and that bubblewrap makes private. */
internal const val TMP: String = "/tmp"

private const val CACHE = ".cache"

/**
 * Directories every command may write whatever the workspace: the temp directory always, plus the shared temp root
 * and the user's cache in `workspace-write`, where cargo, pip and friends keep their caches.
 */
internal fun scratchDirs(
    mode: SandboxMode,
    tempDir: String,
    paths: PathProbe,
): List<String> =
    buildList {
        add(tempDir)
        if (mode == SandboxMode.WORKSPACE_WRITE) {
            add(TMP)
            paths.home()?.let { add(paths.style.join(it, CACHE)) }
        }
    }

/** What a command may write: [scratch] always, the writable roots and `[sandbox].writable` in workspace-write. */
internal fun writable(
    policy: SandboxPolicy,
    writableRoots: List<String>,
    scratch: List<String>,
): List<String> = if (policy.mode == SandboxMode.WORKSPACE_WRITE) scratch + writableRoots + policy.writable else scratch

/** Every writable root joined with every `readonly_in_workspace` entry: the subpaths that stay read-only inside it. */
internal fun readonly(
    style: PathStyle,
    policy: SandboxPolicy,
    writableRoots: List<String>,
): List<String> = writableRoots.flatMap { root -> policy.readonlyInWorkspace.map { style.join(root, it) } }
