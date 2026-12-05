package cox.pluginhost

import cox.protocol.debugQuote

/** One WASI preopen: the host directory [host] appears to the guest as [guest]. */
public data class Mount(
    public val host: String,
    public val guest: String,
    /** The archive's `ro:` prefix: the guest may read and list, and change nothing. */
    public val readOnly: Boolean,
)

/** The WASI set-up of one plugin. */
public data class WasiMounts(
    /** Whether the WASI imports link at all. */
    public val wasi: Boolean,
    /** The preopens, in the order the archive's `BTreeMap` of host keys gave them. */
    public val mounts: List<Mount> = emptyList(),
)

/**
 * What the session knows and the plugin host must not decide: the workspace (`$WORKSPACE`), the parent of every
 * plugin's data directory (`$PLUGIN_DATA` is `<dataBase>/<id>`), and the project's path guard. [confine] is
 * `:sandbox`'s `confine` with [root] as the only root and as the working directory: it returns [input] resolved
 * symlink-safely inside [root], or throws a [cox.protocol.ToolException] with the reason it refused. Injected because
 * `:plugin-host` may not depend on `:sandbox`, and a second copy of the guard is how an escape ships.
 */
public class FsRoots(
    public val workspace: String,
    public val dataBase: String,
    public val confine: (root: String, input: String) -> String,
)

/** Why a granted `fs` root could not become a mount. Always a load refusal. */
public sealed class FsError(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause) {
    /** `fs` was granted but the session gave no roots to resolve it against. */
    public class NoRoots : FsError("filesystem access is granted but this session has no workspace")

    /** The root is not `$WORKSPACE` or `$PLUGIN_DATA`; validation catches it first, this keeps the guard whole. */
    public class Root(
        public val root: String,
    ) : FsError("fs root ${debugQuote(root)} must start with \$WORKSPACE or \$PLUGIN_DATA")

    /** The path guard refused the resolved path. */
    public class Confined(
        public val root: String,
        public val why: String,
        cause: Throwable? = null,
    ) : FsError("fs root ${debugQuote(root)} is refused: $why", cause)

    /** A writable root is, or holds, `.git` or `.cox`, or the workspace itself could not be resolved to check it. */
    public class Protected(
        public val root: String,
        cause: Throwable? = null,
    ) : FsError("fs.write root ${debugQuote(root)} would make .git or .cox writable", cause)

    /** The directory to mount could not be created. */
    public class Unmountable(
        public val root: String,
        cause: Throwable? = null,
    ) : FsError("fs root ${debugQuote(root)} cannot be mounted", cause)
}
