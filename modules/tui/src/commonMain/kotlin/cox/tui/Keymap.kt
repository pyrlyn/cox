package cox.tui

/**
 * Every key the UI knows, in [KEYMAP] order with the user's keys added: the live table key presses resolve through,
 * rebindable from `~/.cox/keybindings.toml` and seeded from Claude Code's `keybindings.json` ([KeymapLoader]).
 * Plugin keys under the leader come with plugins (K7).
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

    /** Two actions on one key in one context, as `doctor` words them. */
    public fun conflicts(): List<String> =
        bindings.flatMapIndexed { i, a ->
            bindings
                .drop(i + 1)
                .filter { it.key == a.key && it.context == a.context && it.action != a.action }
                .map { b -> "${b.shown} in ${a.context.label}: ${a.action} and ${b.action}" }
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
