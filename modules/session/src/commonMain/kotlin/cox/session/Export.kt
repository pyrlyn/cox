package cox.session

import cox.protocol.Config
import cox.protocol.EventTap
import cox.protocol.Providers
import cox.protocol.SessionId
import cox.protocol.Tool
import cox.telemetry.OtlpSetup
import cox.telemetry.SpanNames
import cox.telemetry.Telemetry
import kotlinx.coroutines.Dispatchers
import kotlin.coroutines.CoroutineContext

/** What an export of a session's spans reads of this machine; the config alone decides whether there is one. */
public class TelemetryParts(
    /** OpenTelemetry's standard variables that are set ([OtlpSetup.VARIABLES]). */
    public val environment: Map<String, String> = emptyMap(),
    /** Where the spans are sent from, apart from the session's own work. */
    public val context: CoroutineContext = Dispatchers.Default,
)

/** The session's span export, when the config asks for one that can work, and why not when it cannot. */
internal class Export(
    val telemetry: Telemetry?,
    val warnings: List<String>,
)

internal fun sessionExport(
    id: SessionId,
    config: Config,
    tools: List<Tool>,
    machine: Machine,
): Export {
    val setup = OtlpSetup.of(config.telemetry, machine.home.telemetry.environment)
    val telemetry =
        setup.target?.let { target ->
            Telemetry.of(id, spanNames(config, tools), target, machine.http, machine.home.telemetry.context)
        }
    return Export(telemetry, listOfNotNull(setup.warning))
}

// A section the user added can be named after a company or a host, so only the names cox ships are told.
internal fun spanNames(
    config: Config,
    tools: List<Tool>,
): SpanNames =
    SpanNames(tools.mapTo(HashSet()) { it.spec.name }) { tier ->
        config.tiers[tier].provider.takeIf { it in Providers.BUILTIN } ?: CUSTOM_PROVIDER
    }

private const val CUSTOM_PROVIDER = "custom"

/** One tap that offers each event to both, or the one there is. */
internal fun bothTaps(
    first: EventTap?,
    second: EventTap?,
): EventTap? =
    when {
        first == null -> second
        second == null -> first
        else -> EventTap { seq, event -> first.offer(seq, event).also { second.offer(seq, event) } }
    }
