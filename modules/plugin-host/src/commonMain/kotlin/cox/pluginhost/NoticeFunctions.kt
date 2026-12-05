package cox.pluginhost

import cox.pluginapi.AbiError
import cox.pluginapi.AbiJson
import cox.pluginapi.CapabilityLines
import cox.pluginapi.DesktopNotice
import cox.pluginapi.MAX_NOTICE_ACTIONS
import cox.pluginapi.NoticeLevel
import cox.pluginapi.Surface
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject

/** `cox_log`, `cox_notify` and `cox_desktop_notify`: what a plugin may say, and how loud. */
internal object NoticeFunctions {
    /** Title, body and button labels of one desktop notice, together, in UTF-8 bytes. */
    const val MAX_DESKTOP_NOTICE_BYTES: Int = 4096

    val HANDLERS: List<Pair<HostImport, Handler>> =
        listOf(
            host("cox_log") to { state, _, argument -> log(state, argument) },
            host("cox_notify") to ::notify,
            HostImport(HostFunctions.DESKTOP_MODULE, "cox_desktop_notify") to ::desktopNotify,
        )

    // The level stays raw JSON so a level past `warn` is capped rather than refused.
    @Serializable
    private class Line(
        val level: JsonElement = JsonNull,
        val text: String,
    )

    /** A line in cox's log, from any export; rate-limited per second. */
    private fun log(
        state: HostState,
        argument: JsonElement,
    ): JsonElement {
        val line = parse(Line.serializer(), argument)
        state.log(cap(line.level), line.text)
        return JsonNull
    }

    private fun notify(
        state: HostState,
        export: String,
        argument: JsonElement,
    ): JsonElement {
        state.outsideRender(export)
        val line = parse(Line.serializer(), argument)
        state.notify(cap(line.level), line.text)
        return JsonNull
    }

    /**
     * A notice with buttons for the app to post. Everything the plugin wrote is cleaned, the level is capped at
     * `warn`, and a plugin gets one every ten seconds, so a loop cannot fill the notification centre. The app checks
     * a button's command against the plugin's commands.
     */
    private fun desktopNotify(
        state: HostState,
        export: String,
        argument: JsonElement,
    ): JsonElement {
        // Checked before the grant: "not granted" would mislead for something that can never work here.
        if (state.surface != Surface.Desktop) throw Refused(AbiError.NotOnThisSurface(state.surface))
        state.require(CapabilityLines.DESKTOP_NOTIFY)
        state.outsideRender(export)
        val notice = cleaned(parse(DesktopNotice.serializer(), withCappedLevel(argument)))
        val size = notice.title.utf8() + notice.body.utf8() + notice.actions.sumOf { it.label.utf8() }
        if (size > MAX_DESKTOP_NOTICE_BYTES) throw Refused(AbiError.TooLarge(MAX_DESKTOP_NOTICE_BYTES.toULong()))
        state.postDesktop(notice)
        return JsonNull
    }

    private fun withCappedLevel(argument: JsonElement): JsonElement {
        val fields = argument as? JsonObject
        val level = fields?.get(LEVEL) ?: return argument
        return JsonObject(fields + (LEVEL to AbiJson.encodeToJsonElement(NoticeLevel.serializer(), cap(level))))
    }

    private fun cleaned(notice: DesktopNotice) =
        notice.copy(
            title = clean(notice.title),
            body = clean(notice.body),
            actions = notice.actions.take(MAX_NOTICE_ACTIONS).map { it.copy(label = clean(it.label)) },
        )

    private fun String.utf8(): Int = encodeToByteArray().size

    private const val LEVEL = "level"
}
