package cox.cli

import cox.pluginhost.ArchiveDownloader
import cox.pluginhost.CommandRunner
import cox.pluginhost.SourceRefused
import cox.pluginhost.SystemCommands
import cox.protocol.ProviderException
import cox.provider.Header
import cox.provider.HttpCall
import cox.provider.HttpReply
import cox.provider.HttpTransport
import cox.provider.KitTransport
import cox.provider.redirectLocation
import cox.provider.redirectTarget

/**
 * What `cox plugin install` and `update` reach to fetch a package from outside the machine: the `git` and `tar` runs
 * and the archive's bytes. A test supplies its own; the binary's are the real ones.
 */
internal class PluginFetchers(
    val commands: CommandRunner = SystemCommands,
    val archives: ArchiveDownloader = PlatformArchives,
)

/**
 * Downloads over a client that hands every redirect back, so [TransportArchives] checks each hop; a fresh one per
 * download, so nothing stays open between commands.
 */
private object PlatformArchives : ArchiveDownloader {
    override suspend fun download(
        url: String,
        limit: Long,
    ): ByteArray = KitTransport.withoutRedirects().use { TransportArchives(it).download(url, limit) }
}

private const val SILENCE_S = 60

/** The archive's limit on the redirects one download follows. */
private const val MAX_REDIRECTS = 10

private const val HTTPS = "https://"

/**
 * An [ArchiveDownloader] over an [HttpTransport] that does not follow redirects itself. It follows up to ten, each
 * only to an https URL (the archive's `https_redirects`): the source was checked for https before a byte was
 * fetched, and a hop that stepped down would undo that. The body is refused as soon as it passes the limit, by its
 * declared length or by what has arrived, so a hostile server cannot fill memory.
 */
internal class TransportArchives(
    private val transport: HttpTransport,
) : ArchiveDownloader {
    override suspend fun download(
        url: String,
        limit: Long,
    ): ByteArray {
        var at = url
        repeat(MAX_REDIRECTS + 1) {
            when (val hop = fetch(url, at, limit)) {
                is Hop.Body -> return hop.bytes
                is Hop.Moved -> at = next(at, hop.location)
            }
        }
        throw SourceRefused("cannot download $url: too many redirects")
    }

    private suspend fun fetch(
        url: String,
        at: String,
        limit: Long,
    ): Hop {
        val call = HttpCall(at, listOf(Header("User-Agent", "cox/$COX_VERSION")), timeoutS = SILENCE_S)
        return try {
            transport.exchange(call) { reply ->
                reply.redirectLocation?.let { Hop.Moved(it) } ?: Hop.Body(read(at, reply, limit))
            }
        } catch (failed: ProviderException) {
            throw SourceRefused("cannot download $url: ${failed.message}", failed)
        }
    }

    private fun next(
        from: String,
        location: String,
    ): String {
        val target = redirectTarget(from, location)
        if (!target.startsWith(HTTPS, ignoreCase = true)) {
            throw SourceRefused("refused $target: a redirect away from $HTTPS is refused")
        }
        return target
    }

    private suspend fun read(
        url: String,
        reply: HttpReply,
        limit: Long,
    ): ByteArray {
        if (!reply.ok) throw SourceRefused("cannot download $url: the server answered ${reply.status}")
        if ((reply.headers["content-length"]?.toLongOrNull() ?: 0L) > limit) tooLarge(url, limit)
        val chunks = ArrayList<ByteArray>()
        var total = 0L
        reply.body.collect { chunk ->
            total += chunk.size
            if (total > limit) tooLarge(url, limit)
            chunks += chunk
        }
        val all = ByteArray(total.toInt())
        var at = 0
        for (chunk in chunks) {
            chunk.copyInto(all, at)
            at += chunk.size
        }
        return all
    }

    private fun tooLarge(
        url: String,
        limit: Long,
    ): Nothing = throw SourceRefused("refused $url: the download is longer than $limit bytes")
}

/** What one request of a download answered: the bytes, or where to go next. */
private sealed interface Hop {
    class Body(
        val bytes: ByteArray,
    ) : Hop

    class Moved(
        val location: String,
    ) : Hop
}
