package cox.pluginhost

import cox.protocol.contentDigest
import fs.bytesIfExists
import fs.joinPath
import kotlinx.coroutines.runBlocking
import kotlinx.io.files.Path
import kotlin.test.assertFailsWith

// What the fetch tests build in a scratch folder: git repositories on disk, a package's files and tar archives, so
// nothing reaches the network.

/** Runs `git` for real in [dir]; a failure is the test's. */
internal fun git(
    dir: String,
    vararg args: String,
): String {
    val call =
        Invocation(
            "git",
            listOf("-c", "user.name=Test", "-c", "user.email=test@example.test", "-c", "commit.gpgsign=false") + args,
            dir,
            env = mapOf("GIT_CONFIG_GLOBAL" to "/dev/null", "GIT_CONFIG_SYSTEM" to "/dev/null"),
        )
    val done = runBlocking { SystemCommands.run(call) }
    check(done.success) { "git ${args.toList()} failed: ${done.stderr}" }
    return done.stdout.trim()
}

/** A repository at [root]/work holding [files], tagged `v1` and with a branch `stable`, and a bare clone of it. */
internal class Repo(
    val root: String,
    files: Map<String, String>,
) {
    val work = joinPath(root, "work").toString()
    val bare = joinPath(root, "bare.git").toString()
    val url = "file://$bare"
    val commit: String

    init {
        files.forEach { (path, text) -> write(work, path, text) }
        git(root, "init", "--quiet", work)
        git(work, "add", "-A")
        git(work, "commit", "--quiet", "-m", "one")
        git(work, "tag", "v1")
        git(work, "branch", "stable")
        commit = git(work, "rev-parse", "HEAD")
        git(root, "clone", "--quiet", "--bare", work, bare)
    }
}

/** The files of a plugin whose manifest says `demo`: `plugin.toml` and the module it names. */
internal fun demoFiles(wasm: String = "dummy wasm bytes"): Map<String, String> =
    mapOf(MANIFEST_FILE to DEMO_MANIFEST_TEXT, "plugin.wasm" to wasm)

private const val DEMO_MANIFEST_TEXT =
    "api = 1\nid = \"demo\"\nversion = \"0.1.0\"\nname = \"Demo\"\nwasm = \"plugin.wasm\"\n"

/** One entry of a hand-written tar: [type] is the header's type flag, `0` a file, `5` a directory, `2` a symlink. */
internal class TarEntry(
    val name: String,
    val body: String = "",
    val type: Char = '0',
    val link: String = "",
)

private const val BLOCK = 512

/**
 * A tar archive written byte by byte, so an entry no `tar` would write (a `..` name, an absolute one) can be tried. The
 * header is POSIX ustar: the name and link fields hold up to 100 bytes, the numbers are octal text.
 */
internal fun tarOf(vararg entries: TarEntry): ByteArray {
    val out = ArrayList<Byte>()
    for (entry in entries) {
        val body = entry.body.encodeToByteArray()
        val header = ByteArray(BLOCK)

        fun put(
            at: Int,
            text: String,
        ) = text.encodeToByteArray().copyInto(header, at)
        put(0, entry.name)
        put(100, if (entry.type == '5') "0000755" else "0000644")
        put(108, "0000000")
        put(116, "0000000")
        put(124, body.size.toString(8).padStart(11, '0'))
        put(136, "00000000000")
        header[156] = entry.type.code.toByte()
        put(157, entry.link)
        put(257, "ustar")
        put(263, "00")
        // The checksum counts its own field as spaces.
        put(148, "        ")
        val sum = header.sumOf { it.toInt() and 0xff }
        put(148, sum.toString(8).padStart(6, '0') + "\u0000 ")
        out += header.toList()
        out += body.toList()
        out += ByteArray((BLOCK - body.size % BLOCK) % BLOCK).toList()
    }
    out += ByteArray(BLOCK * 2).toList()
    return out.toByteArray()
}

/** A `.tar.gz` of the folder at [dir], made by the system `tar` as a plugin author would. */
internal fun gzTarOf(dir: String): ByteArray {
    val archive = "$dir.made.tar.gz"
    val done = runBlocking { SystemCommands.run(Invocation("tar", listOf("-czf", archive, "-C", dir, "."), dir)) }
    check(done.success) { "tar failed: ${done.stderr}" }
    return bytesIfExists(Path(archive)) ?: error("no archive")
}

/** An [ArchiveDownloader] that answers from a map and keeps the URLs it was asked for. */
internal class MapDownloads(
    private val bodies: Map<String, ByteArray>,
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

internal fun message(block: () -> Unit): String = assertFailsWith<SourceRefused>(block = block).message.orEmpty()

internal fun fetchWith(
    home: String,
    source: InstallSource,
    downloads: MapDownloads = MapDownloads(emptyMap()),
    runner: CommandRunner = SystemCommands,
    inspect: (Staging, Fetched?) -> Unit = { _, _ -> },
) {
    // The fetched tree lives only as long as its staging, so it is looked at before that closes, on a failure too.
    Staging.create(home).use { staging ->
        var fetched: Fetched? = null
        try {
            fetched = runBlocking { fetchSource(staging, source, runner, downloads) }
        } finally {
            inspect(staging, fetched)
        }
    }
}

internal fun archiveOf(
    bytes: ByteArray,
    url: String = "https://example.test/p.tar.gz",
): Pair<InstallSource.Archive, MapDownloads> =
    checkedArchive(url, contentDigest(bytes)) to MapDownloads(mapOf(url to bytes))

internal val MANIFEST_BODY = demoFiles().getValue(MANIFEST_FILE)

/** [fetchWith] on a fetch that must succeed, [seen] looking at the tree before its staging goes. */
internal fun fetched(
    home: String,
    source: InstallSource,
    downloads: MapDownloads = MapDownloads(emptyMap()),
    seen: (Fetched) -> Unit,
) = fetchWith(home, source, downloads, inspect = { _, fetched -> seen(checkNotNull(fetched)) })
