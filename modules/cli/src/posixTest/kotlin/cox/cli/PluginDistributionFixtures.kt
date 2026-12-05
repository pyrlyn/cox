package cox.cli

import cox.pluginhost.ArchiveDownloader
import cox.pluginhost.Invocation
import cox.pluginhost.SourceRefused
import cox.pluginhost.SystemCommands
import kotlinx.coroutines.runBlocking
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.readByteArray
import kotlin.test.assertTrue

// What the install-from-outside tests build: a git repository on disk, an archive made by the system `tar` and a
// downloader that answers from a map, so nothing reaches the network.

/** Runs the system `git` in [dir], for the test's setup. */
internal fun git(
    dir: Path,
    vararg args: String,
): String {
    val call =
        Invocation(
            "git",
            listOf("-c", "user.name=Test", "-c", "user.email=test@example.test", "-c", "commit.gpgsign=false") + args,
            dir.toString(),
            env = mapOf("GIT_CONFIG_GLOBAL" to "/dev/null", "GIT_CONFIG_SYSTEM" to "/dev/null"),
        )
    val done = runBlocking { SystemCommands.run(call) }
    assertTrue(done.success, "git ${args.toList()} failed: ${done.stderr}")
    return done.stdout.trim()
}

/** A repository whose one commit holds a plugin `demo`, tagged `v1`, and a bare clone of it to install from. */
internal class Repo(
    private val scratch: Scratch,
) {
    val work: Path = scratch.source("repo-work")
    val bare: Path = scratch.source("repo.git")
    val url = "git+file://$bare"

    init {
        scratch.writePlugin(work, "demo")
        git(work, "init", "--quiet")
        git(work, "add", "-A")
        git(work, "commit", "--quiet", "-m", "one")
        git(work, "tag", "v1")
        git(work, "clone", "--quiet", "--bare", ".", bare.toString())
    }

    fun commit(): String = git(work, "rev-parse", "HEAD")

    /** Rebuilds the module, commits it and moves the tag `v1` there, in the repository and in its bare clone. */
    fun moveTag(wasm: String) {
        scratch.write(Path(work, "plugin.wasm"), wasm)
        git(work, "add", "-A")
        git(work, "commit", "--quiet", "-m", "two")
        git(work, "tag", "-f", "v1")
        git(work, "push", "--quiet", "--force", bare.toString(), "v1")
    }
}

/** A `.tar.gz` of a plugin `demo` whose module holds [wasm], made by the system `tar`. */
internal fun Scratch.archive(wasm: String = "dummy wasm bytes"): ByteArray {
    val dir = source("pack-${wasm.hashCode()}")
    writePlugin(dir, "demo")
    write(Path(dir, "plugin.wasm"), wasm)
    val file = "$dir.tar.gz"
    val done =
        runBlocking {
            SystemCommands.run(
                Invocation("tar", listOf("-czf", file, "-C", dir.toString(), "."), dir.toString()),
            )
        }
    assertTrue(done.success, "tar failed: ${done.stderr}")
    return SystemFileSystem.source(Path(file)).buffered().use { it.readByteArray() }
}

/** An [ArchiveDownloader] that answers from [bodies] and keeps what it was asked for. */
internal class ScriptedArchives(
    val bodies: MutableMap<String, ByteArray> = mutableMapOf(),
) : ArchiveDownloader {
    val asked = ArrayList<String>()

    override suspend fun download(
        url: String,
        limit: Long,
    ): ByteArray {
        asked += url
        return bodies[url] ?: throw SourceRefused("cannot download $url: the server answered 404")
    }
}

internal fun fetching(archives: ArchiveDownloader = ScriptedArchives()) =
    Devices(fetch = PluginFetchers(archives = archives))

internal fun Scratch.plugin(
    devices: Devices,
    vararg arguments: String,
    stdin: List<String> = emptyList(),
): Ran = pluginLine(devices, arguments.toList(), stdin)

internal fun Scratch.pluginLine(
    devices: Devices,
    arguments: List<String>,
    stdin: List<String> = emptyList(),
): Ran = cox(listOf("plugin") + arguments, devices = devices, stdin = stdin)
