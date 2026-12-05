package cox.cli

import cox.acp.AcpAgentDrivers
import cox.protocol.Config
import cox.provider.Credentials
import cox.session.Opened
import cox.session.Origin
import cox.session.SessionSpec
import cox.session.StandIns
import cox.session.hostMachine
import cox.session.openSession
import kotlinx.coroutines.CoroutineScope

/**
 * A session in this place as `cox run` builds one: [config], the canned [answer] for `ask_user`, the [origin] it is
 * resumed or started from, `null` for a new one, the environment's provider double and the provider sidecar when
 * there is one; detached `bash` runs in [detached]. [surface] names it to the plugins and to a second process that
 * finds the session held; any surface but headless has someone at it, who is asked `ask_user`'s questions instead.
 */
internal suspend fun RunPlace.open(
    config: Config,
    answer: String?,
    origin: Origin?,
    detached: CoroutineScope,
    surface: String = SessionSpec.HEADLESS,
): Opened {
    val environment = host.environment
    val spec =
        SessionSpec(
            config = config,
            places = places(),
            answer = answer,
            origin = origin,
            surface = surface,
            standIns =
                StandIns(
                    provider = double(environment, host.cwd),
                    asks = surface != SessionSpec.HEADLESS,
                    sidecar = processSidecar(environment, home),
                    acpAgents = AcpAgentDrivers,
                ),
        )
    // Provider keys still come from the environment only; the keyring holds MCP tokens so far.
    val credentials = Credentials({ environment[it] }, { null })
    return openSession(spec, hostMachine(), credentials, detached, mcpHost())
}
