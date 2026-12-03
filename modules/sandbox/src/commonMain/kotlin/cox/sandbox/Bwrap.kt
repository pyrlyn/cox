package cox.sandbox

private const val BIND = "--bind"
private const val RO_BIND = "--ro-bind"
private const val END_OF_OPTIONS = "--"
private const val TRIPLE = 3

/**
 * The bubblewrap argv: user and pid namespaces, `/` read-only, the writable set bound read-write on top, the
 * read-only subpaths bound read-only over that, a private `/tmp`, and no network unless the policy allows it. Pure
 * text like [Seatbelt], so it is tested everywhere; only running it needs Linux.
 */
internal object Bwrap {
    /** The namespaces and mounts every invocation starts with; `bwrap` sets `PR_SET_NO_NEW_PRIVS` itself. */
    private val BASE =
        listOf(
            "--unshare-user",
            "--unshare-pid",
            "--die-with-parent",
            RO_BIND,
            "/",
            "/",
            "--tmpfs",
            TMP,
            "--proc",
            "/proc",
            "--dev",
            "/dev",
        )

    /** A run that proves the host lets us use the namespaces [BASE] needs. */
    val PROBE: List<String> =
        listOf(
            "--unshare-user",
            "--unshare-pid",
            "--die-with-parent",
            RO_BIND,
            "/",
            "/",
            "--proc",
            "/proc",
            "--dev",
            "/dev",
            "/bin/true",
        )

    /**
     * The full argv, `bwrap` first and [shell] last. Bind sources must exist, so missing ones are skipped. The private
     * tmpfs hides the host `/tmp`, so a writable path under it is not bound, which would put the whole host `/tmp`
     * back, unless it is a workspace root, bound so the command's cwd exists. A program that itself lives under
     * `/tmp` is mounted back by [exposeUnderPrivateTmp], one directory and not `/tmp`.
     */
    fun argv(
        paths: PathProbe,
        scope: SandboxScope,
        scratch: List<String>,
        shell: List<String>,
    ): List<String> =
        buildList {
            val style = paths.style
            add("bwrap")
            addAll(BASE)
            for (path in writable(scope.policy, scope.writableRoots, scratch).filter(paths::exists)) {
                val underTmp = style.startsWith(path, TMP) && scope.roots.none { style.samePath(it, path) }
                if (!underTmp) bind(BIND, path)
            }
            val readOnlyRoots = scope.roots.filter { root -> scope.writableRoots.none { style.samePath(it, root) } }
            readOnlyRoots.filter(paths::exists).forEach { bind(RO_BIND, it) }
            readonly(style, scope.policy, scope.writableRoots).filter(paths::exists).forEach { bind(RO_BIND, it) }
            if (!scope.policy.network) add("--unshare-net")
            add(END_OF_OPTIONS)
            addAll(shell)
        }

    /**
     * [argv] with the directories under the private `/tmp` that hold [programs] mounted back read-only, inserted just
     * before `--`, so a plugin binary, an external agent or a `PATH` entry there can be executed. Each mount is the
     * highest directory under `/tmp` that still holds only that program's tree (see [exposeMount]).
     */
    fun exposeUnderPrivateTmp(
        paths: PathProbe,
        argv: List<String>,
        programs: List<String>,
    ): List<String> {
        val at = argv.indexOf(END_OF_OPTIONS)
        if (at < 0) return argv
        val mounts = mutableListOf<String>()
        for (program in programs) {
            val mount = exposeMount(paths, paths.canonicalize(program) ?: program, argv)
            if (mount != null && paths.exists(mount) && mounts.none { paths.style.samePath(it, mount) }) mounts += mount
        }
        val extra = mounts.flatMap { listOf(RO_BIND, it, it) }
        return argv.subList(0, at) + extra + argv.subList(at, argv.size)
    }

    /**
     * Where [program] should be read back from the host `/tmp`, or null when it needs no mount. `/tmp` itself is
     * never bound, which would expose every sibling, and the climb stops before a writable `--bind` that already
     * covers the program or that a wider mount would hide. A path that does not exist counts as a file, so the shape
     * is testable without creating it; [exposeUnderPrivateTmp] drops missing mounts.
     */
    fun exposeMount(
        paths: PathProbe,
        program: String,
        argv: List<String>,
    ): String? {
        val style = paths.style
        val start = mountStart(paths, program)
        return start?.takeUnless { coveredByWritableBind(style, argv, it) }?.let { climb(style, argv, it) }
    }

    // A directory is mounted whole; a file directly in /tmp is mounted alone; any other file starts at its directory.
    private fun mountStart(
        paths: PathProbe,
        program: String,
    ): String? {
        val style = paths.style
        val parent = style.parent(program)
        return when {
            !style.startsWith(program, TMP) || style.samePath(program, TMP) -> null
            paths.isDirectory(program) || (parent != null && style.samePath(parent, TMP)) -> program
            else -> parent
        }
    }

    private fun climb(
        style: PathStyle,
        argv: List<String>,
        start: String,
    ): String {
        var dir = start
        var parent = style.parent(dir)
        while (parent != null && !stopsClimb(style, argv, parent)) {
            dir = parent
            parent = style.parent(dir)
        }
        return dir
    }

    // Climbing to /tmp would expose every sibling; climbing past a writable bind would cover or hide it.
    private fun stopsClimb(
        style: PathStyle,
        argv: List<String>,
        parent: String,
    ): Boolean =
        style.samePath(parent, TMP) ||
            coveredByWritableBind(style, argv, parent) ||
            writableBindInside(style, argv, parent)

    private fun coveredByWritableBind(
        style: PathStyle,
        argv: List<String>,
        mount: String,
    ): Boolean =
        argv.windowed(TRIPLE).any { (flag, bound) ->
            flag == BIND && (style.samePath(mount, bound) || style.startsWith(mount, bound))
        }

    private fun writableBindInside(
        style: PathStyle,
        argv: List<String>,
        parent: String,
    ): Boolean =
        argv.windowed(TRIPLE).any { (flag, bound) ->
            flag == BIND && style.startsWith(bound, parent) && !style.samePath(bound, parent)
        }

    private fun MutableList<String>.bind(
        flag: String,
        path: String,
    ) {
        add(flag)
        add(path)
        add(path)
    }
}
