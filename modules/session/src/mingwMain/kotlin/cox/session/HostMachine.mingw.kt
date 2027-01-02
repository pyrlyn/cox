package cox.session

import cox.ext.KitHeaders
import cox.provider.KitTransport
import cox.sandbox.HostOs
import cox.sandbox.HostProbe
import cox.syntax.TreeSitterParser
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.toKString
import platform.posix.getenv

// Windows has no confined files and no command runner yet (#126), so a session there talks and plans but touches
// nothing; with no shell there is no sandbox to choose either.
public actual fun hostMachine(): Machine =
    Machine(
        http = KitTransport.platform(),
        parser = TreeSitterParser,
        host = WindowsHost,
        files = null,
        shell = null,
        home =
            HomeParts(
                presence = PresenceParts(processId(), ::HostPresenceFiles),
                headers = KitHeaders,
                telemetry = hostTelemetry(),
            ),
    )

private object WindowsHost : HostProbe {
    override val os: HostOs = HostOs.WINDOWS

    override fun sandboxExecInstalled(): Boolean = false

    override fun bwrapWorks(): Boolean = false

    override fun landlockSupported(): Boolean = false

    @OptIn(ExperimentalForeignApi::class)
    override fun tempDir(): String = getenv("TEMP")?.toKString() ?: "C:\\Windows\\Temp"
}
