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

/**
 * What `cox plugin install` and `update` reach to fetch a package from outside the machine: the `git` and `tar` runs
 * and the archive's bytes. A test supplies its own; the binary's are the real ones.
 */
internal class PluginFetchers(
    val commands: CommandRunner = SystemCommands,
    val archives: ArchiveDownloader = PlatformArchives,
)

/** Downloads over the platform HTTP client, a fresh one per download so nothing stays open between commands. */
private object PlatformArchives : ArchiveDownloader {
    override suspend fun download(
        url: String,
        limit: Long,
    ): ByteArray = KitTransport.platform().use { TransportArchives(it).download(url, limit) }
}

private const val SILENCE_S = 60

/**
 * An [ArchiveDownloader] over an [HttpTransport]. The body is refused as soon as it passes the limit, by its declared
 * length or by what has arrived, so a hostile server cannot fill memory. The client follows redirects on its own, so
 * a redirect away from https cannot be refused here; the pinned SHA-256 is what keeps the bytes honest.
 */
internal class TransportArchives(
    private val transport: HttpTransport,
) : ArchiveDownloader {
    override suspend fun download(
        url: String,
        limit: Long,
    ): ByteArray {
        val call = HttpCall(url, listOf(Header("User-Agent", "cox/$COX_VERSION")), timeoutS = SILENCE_S)
        return try {
            transport.exchange(call) { reply -> read(url, reply, limit) }
        } catch (failed: ProviderException) {
            throw SourceRefused("cannot download $url: ${failed.message}", failed)
        }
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
