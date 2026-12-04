package cox.target

/** What went wrong choosing or launching a target. */
public sealed class TargetException(
    message: String,
) : Exception(message) {
    /** A name that a launcher could read as an option or split into words. */
    public class BadName(
        public val name: String,
    ) : TargetException("\"$name\" is not a target name")

    /** The text before the first `:` names no known kind. */
    public class UnknownKind(
        public val kind: String,
    ) : TargetException("\"$kind\" is not a target kind; use ssh, docker, lima or colima")

    /** A remote argument the launcher's remote shell would reinterpret. */
    public class BadToken(
        public val token: String,
    ) : TargetException("\"$token\" cannot be passed to a remote command")

    /** No launcher program at any of the fixed paths. */
    public class NoLauncher(
        public val program: String,
    ) : TargetException("$program not found; set its path in config")

    /** A configured launcher path that is not absolute, so it would be found through the working directory. */
    public class RelativeLauncher(
        public val path: String,
    ) : TargetException("launcher \"$path\" must be an absolute path")

    /** A configured launcher path with no file behind it. */
    public class MissingLauncher(
        public val path: String,
    ) : TargetException("launcher \"$path\" does not exist")

    /** A docker `context` on a target that is not a container. */
    public class ContextNeedsDocker(
        public val target: String,
    ) : TargetException("context applies to docker targets only, not $target")
}

/** How a target is reached. */
public enum class Kind(
    /** The launcher program's name. */
    public val program: String,
    /** The word before the `:` in a target's text. */
    public val prefix: String,
) {
    /** A host over `ssh`. */
    Ssh("ssh", "ssh"),

    /** A running container through `docker exec`. */
    Docker("docker", "docker"),

    /** A Lima instance through `limactl shell`. */
    Lima("limactl", "lima"),

    /** A Colima profile through `colima ssh`. */
    Colima("colima", "colima"),
}

/** Where a session runs. */
public sealed class Target {
    /** How this target is reached. */
    public abstract val kind: Kind

    /** The host, container, instance or profile. */
    public abstract val name: String

    /** `ssh <host>`; the host as ssh reads it (`me@box`, an alias). */
    public data class Ssh(
        val host: String,
    ) : Target() {
        override val kind: Kind get() = Kind.Ssh
        override val name: String get() = host
    }

    /** `docker exec <container>`; [context] is `docker --context`, set from config and never parsed from text. */
    public data class Docker(
        val container: String,
        val context: String? = null,
    ) : Target() {
        override val kind: Kind get() = Kind.Docker
        override val name: String get() = container
    }

    /** `limactl shell <instance>`. */
    public data class Lima(
        val instance: String,
    ) : Target() {
        override val kind: Kind get() = Kind.Lima
        override val name: String get() = instance
    }

    /** `colima ssh --profile <profile>`. */
    public data class Colima(
        val profile: String,
    ) : Target() {
        override val kind: Kind get() = Kind.Colima
        override val name: String get() = profile
    }

    /** The textual form, `kind:name`; it round-trips through [parse]. */
    final override fun toString(): String = "${kind.prefix}:$name"

    public companion object {
        /**
         * `kind:name`, split at the first `:` only, so `ssh:devbox:2222` and `ssh:[::1]` keep their colons in the
         * name.
         */
        public fun parse(text: String): Target {
            val split = text.indexOf(':')
            if (split < 0) throw TargetException.UnknownKind(text)
            val kind = text.substring(0, split)
            val name = text.substring(split + 1)
            checkName(name)
            return when (kind) {
                Kind.Ssh.prefix -> Ssh(name)
                Kind.Docker.prefix -> Docker(name)
                Kind.Lima.prefix -> Lima(name)
                Kind.Colima.prefix -> Colima(name)
                else -> throw TargetException.UnknownKind(kind)
            }
        }
    }
}

/**
 * Refuses a name a launcher could take for an option (`-oProxyCommand=...`) or split into several words. A name is
 * local argv and never reaches a remote shell, so it is stricter than nothing and looser than a token.
 */
public fun checkName(name: String) {
    val bad = name.isEmpty() || name.startsWith('-') || name.any { it.isWhitespace() || it.isISOControl() }
    if (bad) throw TargetException.BadName(name)
}

private const val TOKEN_PUNCTUATION = "-_.,/:=@+\\"

/**
 * Refuses a remote argument unless every character is plainly safe. `ssh`, `limactl shell` and `colima ssh` join
 * their argv into one string for the remote shell, so a quote or `;` in a token would be parsed there; an allow-list
 * is the only rule that stays right for shells nobody listed. `\` is allowed for Windows paths.
 */
public fun checkToken(token: String) {
    val ok = token.isNotEmpty() && token.all { it.isAsciiAlphanumeric() || it in TOKEN_PUNCTUATION }
    if (!ok) throw TargetException.BadToken(token)
}

private fun Char.isAsciiAlphanumeric(): Boolean = this in 'a'..'z' || this in 'A'..'Z' || this in '0'..'9'
