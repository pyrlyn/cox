package cox.session

import cox.ext.HeaderReader
import cox.protocol.Checkpointer
import cox.provider.HttpTransport
import cox.sandbox.CommandRunner
import cox.sandbox.ConfinedFiles
import cox.sandbox.HostProbe
import cox.sandbox.PathProbe
import cox.syntax.SyntaxParser
import cox.tools.BashHost
import cox.tools.web.WebClient

/** What `bash` runs on: the process runner, the filesystem probe the sandbox reads, and the shells of this host. */
public class ShellParts(
    public val runner: CommandRunner,
    public val paths: PathProbe,
    public val bash: BashHost,
    /** Runs the user's hook commands on pipes; `null` runs none. */
    public val pipes: PipedRunner? = null,
)

/**
 * This machine as a session sees it. The platform builds the real one; a test hands in doubles, so assembling a
 * session never needs a real disk, shell or network. A part this host lacks is `null`, and the tools built on it
 * are left out instead of failing at their first call. It takes one parameter per part: grouping two that have nothing
 * in common would only hide them.
 */
@Suppress("LongParameterList")
public class Machine(
    /** How a provider reaches its server. */
    public val http: HttpTransport,
    /** The parse tree behind outlines and the shell risk classifier; `null` asks before every command. */
    public val parser: SyntaxParser?,
    /** The host facts that pick the sandbox backend. */
    public val host: HostProbe,
    /** Confined file access; `null` where cox has none yet (Windows, #126). */
    public val files: ConfinedFiles?,
    /** The shell side; `null` where nothing runs commands yet. */
    public val shell: ShellParts?,
    /** What the machine keeps under a cox home besides the store, and how it reads the homes' extension files. */
    public val home: HomeParts = HomeParts(),
    /** How `web_fetch` reaches the web; `null` where no client keeps to what [WebClient] asks for. */
    public val web: WebClient? = null,
    /** Reads the history of the user's repository, which ranks the repo map; `null` leaves the map in path order. */
    public val git: GitRead? = null,
)

/** What a machine keeps under a cox home besides the store, and what it reads from outside one; `null` is left out. */
public class HomeParts(
    /** The checkpointer of the cox home it is given, over the machine's files; `null` keeps no checkpoints. */
    public val checkpoints: ((home: String, files: ConfinedFiles) -> Checkpointer)? = null,
    /** Where the presence records live; `null` keeps none, so the session neither shows up nor sees the others. */
    public val presence: PresenceParts? = null,
    /**
     * Reads the YAML header of a skill, command or agent file in the homes or the project; `null` reads no extension
     * or instruction files at all, so a test machine never sees the user's real homes.
     */
    public val headers: HeaderReader? = null,
    /** How plugins under the cox home and the project are found and run; `null` loads none. */
    public val plugins: PluginParts? = null,
    /** What the optional span export reads of this machine. */
    public val telemetry: TelemetryParts = TelemetryParts(),
)
