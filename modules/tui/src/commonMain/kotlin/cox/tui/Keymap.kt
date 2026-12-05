package cox.tui

import cox.pluginapi.KeyDecl

/**
 * Every key the UI knows, in [KEYMAP] order with the user's keys added: the live table key presses resolve through,
 * rebindable from `~/.cox/keybindings.toml` and seeded from Claude Code's `keybindings.json` ([KeymapLoader]).
 * Plugin keys live in a table of their own, reached only through the leader, so they never clash with a built-in.
 */
public class Keymap private constructor(
    private val bindings: MutableList<Binding>,
) {
    private data class Binding(
        val shown: String,
        val key: Key,
        val context: KeyContext,
        val action: String,
        val user: Boolean,
    )

    private data class PluginKey(
        val shown: String,
        val key: Key,
        val plugin: String,
        val name: String,
    )

    private val pluginKeys = mutableListOf<PluginKey>()

    /**
     * [plugin]'s keys under the leader, replacing those it declared before. A key that does not parse is dropped, as
     * a bad user binding is. Kept sorted by plugin id, so a clash always goes to the lower id.
     */
    public fun declarePluginKeys(
        plugin: String,
        keys: List<KeyDecl>,
    ) {
        pluginKeys.removeAll { it.plugin == plugin }
        for (decl in keys) {
            val parsed = KeySpec.parse(decl.key) ?: continue
            pluginKeys += PluginKey(KeySpec.shown(decl.key), parsed, plugin, decl.name)
        }
        pluginKeys.sortBy { it.plugin }
    }

    /** The plugin and key name [key] means under the leader, or `null` when no plugin declared it. */
    public fun resolvePluginKey(key: Key): Pair<String, String>? {
        val normalized = KeySpec.normalize(key)
        return pluginKeys.firstOrNull { it.key == normalized }?.let { it.plugin to it.name }
    }

    /**
     * The action [key] means in [context]. A running turn falls back to the idle keys (Enter still sends, and the
     * message queues); the last matching row wins, so a user binding beats a default.
     */
    public fun resolve(
        key: Key,
        context: KeyContext,
    ): KeyAction? {
        val normalized = KeySpec.normalize(key)
        val find = { ctx: KeyContext -> bindings.lastOrNull { it.key == normalized && it.context == ctx } }
        val binding = find(context) ?: if (context == KeyContext.Running) find(KeyContext.Idle) else null
        return binding?.let { KeyAction.fromId(it.action) }
    }

    /** `(key, action)` rows for [context] in [KEYMAP] order, rebound keys in place of the ones they replaced. */
    public fun rows(context: KeyContext): List<Pair<String, String>> {
        val rank = { action: String ->
            KEYMAP.indexOfFirst { it.action == action && it.context == context }.takeIf { it >= 0 } ?: Int.MAX_VALUE
        }
        return bindings.filter { it.context == context }.sortedBy { rank(it.action) }.map { it.shown to it.action }
    }

    /**
     * A user binding of [action] on [key] in each of its contexts; the key leaves any default row there, so only
     * two user bindings conflict. Returns the problem, or `null` when it is bound.
     */
    public fun put(
        action: KeyAction,
        key: String,
    ): String? {
        val parsed = KeySpec.parse(key) ?: return "${action.id}: bad key \"$key\""
        for (context in action.contexts) {
            bindings.removeAll { !it.user && it.key == parsed && it.context == context }
            bindings += Binding(KeySpec.shown(key), parsed, context, action.id, user = true)
        }
        return null
    }

    /** `keybindings.toml`: [action] answers exactly [keys]. Nothing changes when one of them does not parse. */
    public fun rebind(
        action: KeyAction,
        keys: List<String>,
    ): String? {
        keys.firstOrNull { KeySpec.parse(it) == null }?.let { return "${action.id}: bad key \"$it\"" }
        bindings.removeAll { it.action == action.id }
        keys.forEach { put(action, it) }
        return null
    }

    /** Two actions on one key in one context, as `doctor` words them, then two plugins on one key under the leader. */
    public fun conflicts(): List<String> =
        bindings.flatMapIndexed { i, a ->
            bindings
                .drop(i + 1)
                .filter { it.key == a.key && it.context == a.context && it.action != a.action }
                .map { b -> "${b.shown} in ${a.context.label}: ${a.action} and ${b.action}" }
        } +
            pluginKeys.flatMapIndexed { i, a ->
                pluginKeys
                    .drop(i + 1)
                    .filter { it.key == a.key && it.plugin != a.plugin }
                    .map { b -> "<leader> ${a.shown}: plugin ${a.plugin} and plugin ${b.plugin}" }
            }

    public companion object {
        /** [KEYMAP] itself: the literal table is the default keymap. */
        public fun default(): Keymap =
            Keymap(
                KEYMAP
                    .mapNotNull { row ->
                        KeySpec.parse(row.key)?.let { Binding(row.key, it, row.context, row.action, user = false) }
                    }.toMutableList(),
            )
    }
}
