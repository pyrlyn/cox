package cox.cli

import cox.acp.AcpAgentDrivers
import cox.acp.AcpServer
import cox.acp.FactoryException
import cox.acp.FactoryRequest
import cox.acp.Hosted
import cox.acp.SessionFactory
import cox.acp.clientTools
import cox.config.ConfigException
import cox.config.LoadedConfig
import cox.core.notice
import cox.jsonrpc.RpcTransport
import cox.protocol.Config
import cox.protocol.Level
import cox.protocol.ProviderException
import cox.protocol.StoreException
import cox.provider.Credentials
import cox.session.SessionException
import cox.session.SessionSpec
import cox.session.StandIns
import cox.session.hostMachine
import cox.session.openSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.io.IOException
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem

internal const val ACP = "acp"

/**
 * `cox acp`: the Agent Client Protocol server on [transport] (stdio from the command line) until the client goes
 * away. Each session opens the way `cox run` opens its own, in the folder the client names and with the config
 * [load] reads there; the file and shell tools go through the client when it offers them.
 */
internal suspend fun serveAcp(
    place: RunPlace,
    load: (Path) -> LoadedConfig,
    transport: RpcTransport,
): Int {
    // Where a detached `bash` keeps running; it ends with the server.
    val context = currentCoroutineContext()
    val detached = CoroutineScope(context + SupervisorJob(context[Job]))
    try {
        AcpServer(AcpFactory(place, load, detached)).serve(transport)
    } finally {
        detached.cancel()
    }
    return EXIT_OK
}

private class AcpFactory(
    private val place: RunPlace,
    private val load: (Path) -> LoadedConfig,
    private val detached: CoroutineScope,
) : SessionFactory {
    override suspend fun create(request: FactoryRequest): Hosted = refusing { open(request) }

    private suspend fun open(request: FactoryRequest): Hosted {
        val environment = place.host.environment
        val cwd = SystemFileSystem.resolve(Path(request.cwd))
        val loaded = load(cwd)
        val places = place.places(cwd)
        val config = loaded.config.withRoots(request.roots, places.projectRoot ?: places.cwd)
        val spec =
            SessionSpec(
                config,
                places,
                surface = ACP,
                standIns =
                    StandIns(
                        provider = double(environment, place.host.cwd),
                        tools = clientTools(request.link, request.clientFs, request.clientTerminal),
                        sidecar = processSidecar(environment, place.home),
                        acpAgents = AcpAgentDrivers,
                    ),
            )
        // Provider keys come from the environment only, as in `cox run`; the keyring holds MCP tokens so far.
        val credentials = Credentials({ environment[it] }, { null })
        val opened = openSession(spec, hostMachine(), credentials, detached, place.mcpHost())
        // stdout carries the protocol, so a guard warning reaches the client as a notice ahead of any prompt.
        loaded.violations.forEach { opened.session.notice(Level.WARN, guardWarning(it)) }
        return Hosted(opened.session) { opened.close() }
    }
}

/**
 * The client's extra directories join the default workspace root (the git checkout of the working directory, else
 * the directory) rather than replace it; a config that names its roots keeps them, with the client's after.
 */
private fun Config.withRoots(
    extra: List<String>,
    default: String,
): Config {
    if (extra.isEmpty()) return this
    val roots = core.workspaceRoots.ifEmpty { listOf(default) }
    return copy(core = core.copy(workspaceRoots = roots + extra))
}

/** Every reason a session cannot open, as the error the client's `session/new` is answered with. */
private suspend fun <T> refusing(open: suspend () -> T): T {
    val why: Exception =
        try {
            return open()
        } catch (e: SessionException) {
            e
        } catch (e: ConfigException) {
            e
        } catch (e: ProviderException) {
            e
        } catch (e: StoreException) {
            e
        } catch (e: IOException) {
            e
        }
    throw FactoryException(why.message.orEmpty(), why)
}
