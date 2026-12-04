package cox.session

import cox.provider.KitTransport
import cox.sandbox.PosixCommandRunner
import cox.sandbox.PosixConfinedFiles
import cox.sandbox.PosixHostProbe
import cox.sandbox.PosixPathProbe
import cox.syntax.TreeSitterParser
import cox.tools.GitCheckpointer
import cox.tools.posixBashHost

public actual fun hostMachine(): Machine =
    Machine(
        http = KitTransport.platform(),
        parser = TreeSitterParser,
        host = PosixHostProbe,
        files = PosixConfinedFiles,
        shell = ShellParts(PosixCommandRunner, PosixPathProbe, posixBashHost()),
        checkpoints = { home, files -> GitCheckpointer(home, files) },
    )
