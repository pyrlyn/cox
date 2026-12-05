package cox.pluginhost

import cox.pluginapi.AbiJson
import cox.pluginapi.HookCall
import cox.protocol.CoxJson
import cox.protocol.Hook
import cox.protocol.HookEvent
import cox.protocol.HookOutcome
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonElement
import kotlin.time.Duration

/**
 * One plugin as a hook source (the archive's `PluginHooks`): the guest's `cox_hook` export behind the protocol's
 * [Hook], so plugin hooks are one more source of the session's hook chain, never a second mechanism. Only the events
 * of its `hooks:<Event>` grant lines reach the guest.
 *
 * [timeout] is the session's `hooks.timeout_s`; [PluginHost.call] cuts it to the plugin's own call budget, so the
 * deadline is the smaller of the two, as in the archive.
 */
public class PluginHooks(
    public val id: String,
    private val host: PluginHost,
    granted: Set<String>,
    private val timeout: Duration,
) : Hook {
    private val events = granted.filter { it.startsWith(GRANT_PREFIX) }.map { it.removePrefix(GRANT_PREFIX) }.toSet()

    override fun interested(event: HookEvent): Boolean = event.hookName in events

    /**
     * Every failure (a trap, a timeout, a missing export, an answer that is not a hook outcome) is
     * [HookOutcome.Failed], which the session warns about and skips when it fails open.
     */
    override suspend fun run(
        event: HookEvent,
        payload: JsonElement,
    ): HookOutcome {
        if (!interested(event)) return HookOutcome.Continue
        // `HookCall.event` is the protocol's own form of the event, as the archive serialised it.
        val call = HookCall(CoxJson.encodeToJsonElement(HookEvent.serializer(), event), payload)
        val input = AbiJson.encodeToString(HookCall.serializer(), call).encodeToByteArray()
        return try {
            val output =
                host.call(Lane.CONTROL, EXPORT, input, timeout)
                    ?: return failed("grants hooks but has no $EXPORT export")
            // The outcome is the protocol's, tagged `type` as shell hooks and the core read it, not the ABI's `kind`.
            CoxJson.decodeFromString(HookOutcome.serializer(), output.decodeToString())
        } catch (error: PluginError) {
            failed(error.message.orEmpty())
        } catch (bad: SerializationException) {
            failed("the answer is not a hook outcome: ${bad.message}")
        } catch (bad: IllegalArgumentException) {
            failed("the answer is not a hook outcome: ${bad.message}")
        }
    }

    private fun failed(why: String): HookOutcome = HookOutcome.Failed("plugin $id: $why")

    public companion object {
        /** The guest export a plugin hook runs. */
        public const val EXPORT: String = "cox_hook"

        /** The grant line prefix of a hook event (`hooks:PostToolUse`). */
        public const val GRANT_PREFIX: String = "hooks:"
    }
}
