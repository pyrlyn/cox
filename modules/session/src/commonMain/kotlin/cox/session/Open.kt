package cox.session

import cox.core.ExecPath
import cox.core.Session
import cox.core.SessionSetup
import cox.core.notice
import cox.memory.memoryHome
import cox.protocol.Config
import cox.protocol.Level
import cox.protocol.Provider
import cox.protocol.SandboxMode
import cox.protocol.SessionId
import cox.protocol.Tool
import cox.provider.Credentials
import cox.sandbox.backend
import cox.store.Claim
import cox.store.SessionLock
import cox.store.SqliteStore
import cox.store.claimSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.io.files.Path

/** Where a session lives on this machine. */
public class Places(
    /** The working directory, canonical, as the model is told and as relative paths are read. */
    public val cwd: String,
    /** The cox home: the store, the checkpoints and the memory live here. */
    public val home: Path,
    /** The user's home, which `~/` in permission rules stands for. */
    public val userHome: String? = null,
    /** The git checkout [cwd] is in: the workspace when the config names no root. */
    public val projectRoot: String? = null,
)

/** Everything [openSession] needs. [config] is the effective config the surface loaded from its own flags. */
public class SessionSpec(
    public val config: Config,
    public val places: Places,
    /** What `ask_user` answers when nobody is there to ask. */
    public val answer: String? = null,
    /** The session to reopen; `null` starts a new one. */
    public val resume: SessionId? = null,
    /** Who drives the session (`headless`, `acp`, `app`), named to a second process that tries to open it. */
    public val surface: String = HEADLESS,
    /** A provider that replaces the configured one: the scripted and replay doubles the command line wires in. */
    public val provider: Provider? = null,
) {
    public companion object {
        public const val HEADLESS: String = "headless"
    }
}

/** A built session and what it holds open; [close] ends the session and gives everything back. */
public class Opened internal constructor(
    public val session: Session,
    /** [SessionSpec.config] with the defaults [openSession] filled in. */
    public val config: Config,
    private val store: SqliteStore,
    private val lock: SessionLock,
) {
    /** Ends the session, then releases its lock and the store; safe to call twice. */
    public suspend fun close() {
        withContext(NonCancellable) {
            try {
                session.end()
            } finally {
                lock.release()
                store.close()
            }
        }
    }
}

/**
 * Opens the store under the cox home, picks the provider, builds the tools this machine can back and starts (or
 * reopens) the session. A session another process drives is refused: one writer per rollout. [served] tools, which
 * another party backs (the ACP client's), take the place of the built-in ones of their names.
 */
public suspend fun openSession(
    spec: SessionSpec,
    machine: Machine,
    credentials: Credentials,
    detached: CoroutineScope,
    served: List<Tool> = emptyList(),
): Opened {
    val shell = machine.shell
    // A host where nothing runs commands has nothing to confine either, so it raises no notice.
    val approval =
        shell?.let {
            effectiveApproval(backend(machine.host, spec.config.sandbox.linuxBackend), spec.config.permissions.approval)
        }
    val config = settled(spec, approval)
    val provider = spec.provider ?: providerFor(config, machine.http, credentials)
    val places = spec.places
    val store = SqliteStore.open(places.home)
    var lock: SessionLock? = null
    var opened = false
    try {
        spec.resume?.let { lock = claim(store, it, spec.surface) }
        val files = machine.files
        val tools =
            builtinTools(
                machine,
                ToolSources(spec.answer, store, memoryHome(places.home, places.cwd), detached, served),
            )
        val setup =
            SessionSetup(
                config = config,
                provider = provider,
                tools = tools,
                store = store,
                archive = store,
                cwd = places.cwd,
                home = places.userHome,
                confines = approval != null && approval.notice == null,
                checkpointer = files?.let { machine.checkpoints?.invoke(places.home.toString(), it) },
            )
        val session = spec.resume?.let { Session.resume(setup, it) } ?: Session.open(setup)
        val held = lock ?: claim(store, session.id, spec.surface)
        approval?.notice?.let { session.notice(Level.SECURITY, it) }
        // The surface keeps this line up while commands run with the sandbox off.
        if (shell != null && config.sandbox.mode == SandboxMode.DANGER_FULL_ACCESS) {
            session.notice(Level.SECURITY, ExecPath.DANGER_FULL_ACCESS)
        }
        return Opened(session, config, store, held).also { opened = true }
    } finally {
        // A failed open gives back what it took, so the store and the session are free for the next attempt.
        if (!opened) {
            withContext(NonCancellable) {
                lock?.release()
                store.close()
            }
        }
    }
}

// An empty `core.workspace_roots` means the git checkout of the working directory, else the directory itself.
private fun settled(
    spec: SessionSpec,
    approval: EffectiveApproval?,
): Config {
    val config = spec.config
    val roots = config.core.workspaceRoots.ifEmpty { listOf(spec.places.projectRoot ?: spec.places.cwd) }
    return config.copy(
        core = config.core.copy(workspaceRoots = roots),
        permissions = config.permissions.copy(approval = approval?.policy ?: config.permissions.approval),
    )
}

private suspend fun claim(
    store: SqliteStore,
    id: SessionId,
    surface: String,
): SessionLock =
    when (val claim = store.claimSession(id, surface)) {
        is Claim.Held -> claim.lock
        is Claim.Busy -> throw SessionException(SessionError.Busy(id, claim.holder.toString()))
    }
