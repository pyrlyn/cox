package cox.cli

import cox.provider.sidecar.ProcessLauncher
import cox.provider.sidecar.SidecarHost
import cox.provider.sidecar.SidecarLocation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlin.concurrent.AtomicReference
import kotlin.experimental.ExperimentalNativeApi

// Looked up once: `null` inside means this machine has no sidecar.
private class Found(
    val host: SidecarHost?,
)

private val found = AtomicReference<Found?>(null)

/**
 * The provider sidecar of this process, shared by every session it opens (`cox acp` opens many), or `null` when
 * Java or the jar is missing, or `COX_SIDECAR=off`. Nothing starts here: the sidecar starts on the first call and
 * ends when cox does, as its stdin closes.
 */
@OptIn(ExperimentalNativeApi::class)
internal fun processSidecar(
    environment: Map<String, String>,
    home: Path,
): SidecarHost? {
    found.value?.let { return it.host }
    val windows = Platform.osFamily == OsFamily.WINDOWS
    val command = SidecarLocation.find(environment, home.toString(), { SystemFileSystem.exists(Path(it)) }, windows)
    // A supervisor: a sidecar that dies must not take the sessions with it.
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val candidate = Found(command?.let { SidecarHost(ProcessLauncher(it), scope) })
    // Two sessions opening at once both look; the first answer is the one every session shares.
    return if (found.compareAndSet(null, candidate)) candidate.host else found.value?.host
}
