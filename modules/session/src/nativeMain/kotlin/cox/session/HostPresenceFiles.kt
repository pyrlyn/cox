package cox.session

import fs.WriteOptions
import fs.bytesIfExists
import fs.listDir
import fs.removeFile
import kotlinx.io.IOException
import kotlinx.io.files.Path

/** The presence folder of the cox [home] on this machine's disk. */
public class HostPresenceFiles(
    home: Path,
) : PresenceFiles {
    private val dir = Presences.dir(home)

    // A heartbeat goes out on every tool call and is worthless after a crash, so it is not synced to the disk.
    private val replace = WriteOptions(durable = false, createParent = true)

    override fun names(): List<String> = quietly(emptyList()) { listDir(dir) }

    override fun read(name: String): ByteArray? = quietly(null) { bytesIfExists(Path(dir, name)) }

    override fun write(
        name: String,
        bytes: ByteArray,
    ): Unit = quietly(Unit) { replace.write(Path(dir, name), bytes) }

    override fun remove(name: String): Unit = quietly(Unit) { removeFile(Path(dir, name)) }

    private inline fun <T> quietly(
        failed: T,
        block: () -> T,
    ): T =
        try {
            block()
        } catch (_: IOException) {
            failed
        }
}
