package cox.pluginhost

/**
 * A plugin load or call failed. Callers fail open on every kind: the plugin, or the one call, is skipped and the
 * session goes on. The messages are the archive's (`crates/cox-plugin/src/error.rs`).
 */
public sealed class PluginError(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause) {
    /** This platform has no WebAssembly engine yet: Windows until kwa builds for it, and the JVM test target. */
    public class Unavailable : PluginError("plugins are not available on this platform yet")

    /** `plugin.toml` did not parse or did not pass validation. */
    public class Manifest(
        detail: String,
        cause: Throwable? = null,
    ) : PluginError("plugin manifest is invalid: $detail", cause)

    /** The module did not decode, validate, link or initialize. */
    public class Load(
        detail: String,
        cause: Throwable? = null,
    ) : PluginError("plugin failed to load: $detail", cause)

    /** A required export is missing; only `cox_init` is required. */
    public class MissingExport(
        public val export: String,
    ) : PluginError("plugin does not export `$export`")

    /** The call ran past its deadline, measured in gas until kwa can interrupt a call from another thread. */
    public class Timeout(
        public val export: String,
        cause: Throwable? = null,
    ) : PluginError("plugin call `$export` passed its deadline and was cancelled", cause)

    /** The plugin asked for more memory than its cap allows. */
    public class OutOfMemory(
        public val export: String,
        cause: Throwable? = null,
    ) : PluginError("plugin call `$export` hit the memory cap", cause)

    /** The guest trapped, a kernel function refused it, or it reported an error of its own through `error_set`. */
    public class Trap(
        public val export: String,
        public val detail: String,
        cause: Throwable? = null,
    ) : PluginError("plugin call `$export` failed: $detail", cause)

    /** A payload was not the JSON of its ABI type. */
    public class Payload(
        detail: String,
        cause: Throwable? = null,
    ) : PluginError("plugin payload is not the expected JSON: $detail", cause)

    /** The queue of the call's lane is full. */
    public class Busy : PluginError("plugin queue is full")

    /** The plugin's worker has stopped. */
    public class Stopped : PluginError("plugin worker has stopped")
}
