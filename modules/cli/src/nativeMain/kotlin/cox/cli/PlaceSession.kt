package cox.cli

import cox.protocol.Config
import cox.protocol.SessionId
import cox.provider.Credentials
import cox.session.Opened
import cox.session.Origin
import cox.session.SessionSpec
import cox.session.StandIns
import cox.session.hostMachine
import cox.session.openSession
import kotlinx.coroutines.CoroutineScope

/**
 * A session in this place as `cox run` builds one: [config], the canned [answer] for `ask_user`, the session to
 * [resume] or `null` for a new one, the environment's provider double and the provider sidecar when there is one;
 * detached `bash` runs in [detached]. A new session with a [child] origin starts from that parent.
 */
internal suspend fun RunPlace.open(
    config: Config,
    answer: String?,
    resume: SessionId?,
    detached: CoroutineScope,
    child: Origin.Child? = null,
): Opened {
    val environment = host.environment
    val spec =
        SessionSpec(
            config = config,
            places = places(),
            answer = answer,
            origin = child ?: resume?.let(Origin::Resume),
            standIns =
                StandIns(
                    provider = double(environment, host.cwd),
                    sidecar = processSidecar(environment, home),
                ),
        )
    // Provider keys still come from the environment only; the keyring holds MCP tokens so far.
    val credentials = Credentials({ environment[it] }, { null })
    return openSession(spec, hostMachine(), credentials, detached, mcpHost())
}
