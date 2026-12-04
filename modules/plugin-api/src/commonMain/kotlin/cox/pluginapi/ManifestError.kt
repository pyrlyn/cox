package cox.pluginapi

/** Why a parsed manifest is refused; the messages are the archive's. */
public sealed interface ManifestError {
    /** What a plugin author reads. */
    public val message: String

    /** `api` is not [API_MAJOR]. */
    public data class ApiMajor(
        val found: UInt,
    ) : ManifestError {
        override val message: String get() = "api = $found, but this host speaks api = $API_MAJOR"
    }

    /** `id` breaks `^[a-z][a-z0-9-]{1,23}$`. */
    public data class Id(
        val id: String,
    ) : ManifestError {
        override val message: String get() = "plugin id ${id.debugQuoted()} must match ^[a-z][a-z0-9-]{1,23}$"
    }

    /** A name would break the model tool-name rule once prefixed. */
    public data class ToolName(
        val name: String,
    ) : ManifestError {
        override val message: String get() = "${name.debugQuoted()} does not fit [a-zA-Z0-9_-]{1,64} once prefixed"
    }

    /** A `net` entry is a URL or otherwise not a host pattern. */
    public data class NetHost(
        val entry: String,
    ) : ManifestError {
        override val message: String
            get() = "net entry ${entry.debugQuoted()} must be a host pattern such as api.github.com, not a URL"
    }

    /** An `fs` root escapes `$WORKSPACE` and `$PLUGIN_DATA`. */
    public data class FsRoot(
        val root: String,
    ) : ManifestError {
        override val message: String
            get() = "fs root ${root.debugQuoted()} must be \$WORKSPACE, \$PLUGIN_DATA or a path inside them"
    }

    /** A `ui.render` target is neither `tool:<name>` nor `item:assistant_message`. */
    public data class RenderTarget(
        val target: String,
    ) : ManifestError {
        override val message: String
            get() = "ui.render target ${target.debugQuoted()} must be tool:<name> or item:assistant_message"
    }

    /** An `[[mcp]]` entry has both or neither of `command` and `url`. */
    public data class McpTransport(
        val name: String,
    ) : ManifestError {
        override val message: String get() = "[[mcp]] ${name.debugQuoted()} needs exactly one of command or url"
    }

    /** A `key_env` is not an env var name. */
    public data class KeyEnv(
        val value: String,
    ) : ManifestError {
        override val message: String
            get() = "key_env ${value.debugQuoted()} must be an env var name such as CURSOR_API_KEY, not a value"
    }

    /** An `env` map key is not an env var name. */
    public data class EnvName(
        val key: String,
    ) : ManifestError {
        override val message: String
            get() = "env key ${key.debugQuoted()} must be an env var name such as RUST_LOG, not a value"
    }

    /** `wasm` is absent, but the manifest declares something besides the data-only tables. */
    public data object MissingWasm : ManifestError {
        override val message: String
            get() =
                "wasm is required unless the package only declares [[mcp]], [[language_servers]], " +
                    "[[debug_adapters]], [[agents]] and [[skills]] (PL§13/§14)"
    }

    /** A `[[language_servers]]` or `[[debug_adapters]]` `command` is empty. */
    public data class EmptyCommand(
        val name: String,
    ) : ManifestError {
        override val message: String get() = "${name.debugQuoted()} needs a non-empty command"
    }

    /** Two `[[language_servers]]` entries share a name. */
    public data class DuplicateLanguageServer(
        val name: String,
    ) : ManifestError {
        override val message: String get() = "[[language_servers]] name ${name.debugQuoted()} is declared twice"
    }

    /** Two `[[debug_adapters]]` entries share a name. */
    public data class DuplicateDebugAdapter(
        val name: String,
    ) : ManifestError {
        override val message: String get() = "[[debug_adapters]] name ${name.debugQuoted()} is declared twice"
    }

    /** A `[[language_servers]]` entry names neither `languages` nor `globs`, so no buffer could ever start it. */
    public data class LanguageServerUnrouted(
        val name: String,
    ) : ManifestError {
        override val message: String
            get() = "[[language_servers]] ${name.debugQuoted()} needs languages or globs, or it never starts"
    }

    /** A `[[debug_adapters]]` entry has no `languages`, so no debug session could ever start it. */
    public data class DebugAdapterUnrouted(
        val name: String,
    ) : ManifestError {
        override val message: String
            get() = "[[debug_adapters]] ${name.debugQuoted()} needs languages, or it never starts"
    }

    /** An `[[agents]]` file is absolute, climbs out with `..`, or is not a `.md` file. */
    public data class AgentFile(
        val file: String,
    ) : ManifestError {
        override val message: String
            get() = "[[agents]] file ${file.debugQuoted()} must be a relative .md path inside the package, with no .."
    }

    /** Two `[[agents]]` entries share a name. */
    public data class DuplicateAgent(
        val name: String,
    ) : ManifestError {
        override val message: String get() = "[[agents]] name ${name.debugQuoted()} is declared twice"
    }

    /** A `[[skills]]` name breaks the Agent Skills name rule. */
    public data class SkillName(
        val name: String,
    ) : ManifestError {
        override val message: String
            get() = "[[skills]] name ${name.debugQuoted()} must be 1-64 lowercase letters, digits and -"
    }

    /** A `[[skills]]` dir leaves the package or is not named for its skill. */
    public data class SkillDir(
        val dir: String,
    ) : ManifestError {
        override val message: String
            get() =
                "[[skills]] dir ${dir.debugQuoted()} must be a relative path inside the package, with no .., " +
                    "ending in the skill's name"
    }

    /** Two `[[skills]]` entries share a name. */
    public data class DuplicateSkill(
        val name: String,
    ) : ManifestError {
        override val message: String get() = "[[skills]] name ${name.debugQuoted()} is declared twice"
    }

    /** `surfaces = []`: a plugin that loads nowhere is a mistake, not a choice. */
    public data object NoSurfaces : ManifestError {
        override val message: String
            get() = "surfaces must name at least one of terminal, desktop, headless, acp"
    }

    /** A surface part is requested, but `surfaces` leaves that surface out, so it could never run. */
    public data class SurfaceTable(
        val surface: String,
    ) : ManifestError {
        override val message: String get() = "$surface capabilities need $surface in surfaces"
    }
}
