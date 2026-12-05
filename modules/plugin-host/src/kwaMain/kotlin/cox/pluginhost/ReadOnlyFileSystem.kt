package cox.pluginhost

import kwa.wasi.Errno
import kwa.wasi.TimeChange
import kwa.wasi.WasiException
import kwa.wasi.WasiFile
import kwa.wasi.WasiFileSystem

/**
 * A `fs.read` mount, the archive's `ro:` preopen: the guest reads and lists [inner] and changes nothing. kwa gives
 * every preopen full rights, so the refusal is here; it answers `EPERM`, as Wasmtime's read-only directory did. Reads
 * pass through by delegation, so a kwa bump that adds a member to [WasiFileSystem] must be checked against this list.
 */
internal class ReadOnlyFileSystem(
    private val inner: WasiFileSystem,
) : WasiFileSystem by inner {
    override fun openFile(
        path: List<String>,
        read: Boolean,
        write: Boolean,
        create: Boolean,
        exclusive: Boolean,
        truncate: Boolean,
    ): WasiFile {
        if (write || create || truncate) refuse()
        return ReadOnlyFile(inner.openFile(path, read, write = false, create = false, exclusive, truncate = false))
    }

    override fun createDirectory(path: List<String>) = refuse()

    override fun removeDirectory(path: List<String>) = refuse()

    override fun unlink(path: List<String>) = refuse()

    override fun rename(
        from: List<String>,
        to: List<String>,
    ) = refuse()

    override fun symlink(
        target: String,
        path: List<String>,
    ) = refuse()

    override fun link(
        from: List<String>,
        to: List<String>,
    ) = refuse()

    override fun setTimes(
        path: List<String>,
        accessed: TimeChange,
        modified: TimeChange,
    ) = refuse()
}

// An open descriptor can still change its file's size and times; a read-only mount refuses those too.
private class ReadOnlyFile(
    private val inner: WasiFile,
) : WasiFile by inner {
    override fun write(
        position: Long,
        buffer: ByteArray,
        offset: Int,
        length: Int,
    ): Int = refuse()

    override fun setSize(size: Long) = refuse()

    override fun setTimes(
        accessed: TimeChange,
        modified: TimeChange,
    ) = refuse()
}

private fun refuse(): Nothing = throw WasiException(Errno.Permission, "the mount is read-only")
