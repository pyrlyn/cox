package cox.session

import cox.ext.KitHeaders
import cox.provider.KitTransport
import cox.sandbox.PosixCommandRunner
import cox.sandbox.PosixConfinedFiles
import cox.sandbox.PosixHostProbe
import cox.sandbox.PosixPathProbe
import cox.syntax.TreeSitterParser
import cox.tools.GitCheckpointer
import cox.tools.posixBashHost
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO

public actual fun hostMachine(): Machine =
    Machine(
        http = KitTransport.platform(),
        parser = TreeSitterParser,
        host = PosixHostProbe,
        files = FilesOn(PosixConfinedFiles, Dispatchers.IO),
        shell = ShellParts(PosixCommandRunner, PosixPathProbe, posixBashHost(), KitPipedRunner),
        home =
            HomeParts(
                checkpoints = { home, files -> GitCheckpointer(home, files) },
                presence = PresenceParts(processId(), ::HostPresenceFiles),
                headers = KitHeaders,
                plugins = hostPlugins(),
                telemetry = hostTelemetry(),
            ),
        git = HostGit,
    )
