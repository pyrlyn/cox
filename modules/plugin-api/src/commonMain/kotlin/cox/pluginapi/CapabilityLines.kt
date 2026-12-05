package cox.pluginapi

/**
 * The capability lines a grant holds, spelled as the archive's `grant::capability_list` wrote them and its host
 * functions checked them: a flag is its own name, an entry of a list capability is `<kind>:<item>`.
 */
public object CapabilityLines {
    /** The per-plugin key-value store. */
    public const val KV: String = "kv"

    /** The event-folded context snapshot. */
    public const val CONTEXT: String = "context"

    /** `cox_model_call` up to the cheap tier. */
    public const val MODEL_CHEAP: String = "model:cheap"

    /** `cox_model_call` up to the coding tier, which covers the cheap one. */
    public const val MODEL_CODE: String = "model:code"

    /** `cox_desktop_notify`. */
    public const val DESKTOP_NOTIFY: String = "desktop.notify"

    /** The desktop canvas pane. */
    public const val DESKTOP_CANVAS: String = "desktop.canvas"

    /** The kind of `net:<host pattern>` lines, and the capability `cox_http` names when there are none. */
    public const val NET: String = "net"

    /** The kind of `invoke:<tool>` lines. */
    public const val INVOKE: String = "invoke"

    /** The kind of `hooks:<event>` lines. */
    public const val HOOKS: String = "hooks"

    /**
     * The capability the `ui.` lines belong to: `ui.status`, `ui.panel`, `ui.overlay`, `ui.commands` and
     * `ui.render:<target>`.
     */
    public const val UI: String = "ui"

    /** The line of [item] in the list capability [kind], such as `invoke:bash`. */
    public fun entry(
        kind: String,
        item: String,
    ): String = "$kind$SEPARATOR$item"

    /** The items of the [kind] entries among [lines], in their order. */
    public fun items(
        kind: String,
        lines: Iterable<String>,
    ): List<String> = lines.mapNotNull { it.removePrefix("$kind$SEPARATOR").takeIf { item -> item != it } }

    private const val SEPARATOR = ':'
}
