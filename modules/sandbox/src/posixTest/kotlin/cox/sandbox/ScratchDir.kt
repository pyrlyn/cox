package cox.sandbox

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.cstr
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.pointed
import kotlinx.cinterop.ptr
import kotlinx.cinterop.toKString
import platform.posix.closedir
import platform.posix.getenv
import platform.posix.mkdtemp
import platform.posix.opendir
import platform.posix.readdir
import platform.posix.rmdir
import platform.posix.unlink

/**
 * A fresh directory from `mkdtemp` under the temp directory, removed with everything in it on [close]. [base] is its
 * canonical path; [spelled] is the same directory reached through `$TMPDIR` as given, which on macOS sits behind the
 * `/var` -> `/private/var` symlink like a real symlinked root.
 */
class ScratchDir : AutoCloseable {
    val base: String
    val spelled: String

    init {
        val tmp = tempDir()
        val canonicalTmp = checkNotNull(PosixPathProbe.canonicalize(tmp)) { "canonicalize $tmp" }
        base = makeTemp("$canonicalTmp/cox-sandbox-XXXXXX")
        spelled = "$tmp/${base.substringAfterLast('/')}"
    }

    override fun close() {
        removeTree(base)
    }

    @OptIn(ExperimentalForeignApi::class)
    private fun tempDir(): String = getenv("TMPDIR")?.toKString()?.trimEnd('/')?.ifEmpty { null } ?: "/tmp"

    @OptIn(ExperimentalForeignApi::class)
    private fun makeTemp(template: String): String =
        memScoped {
            val buffer = template.cstr.ptr
            checkNotNull(mkdtemp(buffer)) { "mkdtemp $template" }.toKString()
        }
}

/** The names inside the directory [dir], sorted, without `.` and `..`. */
@OptIn(ExperimentalForeignApi::class)
fun names(dir: String): List<String> {
    val stream = checkNotNull(opendir(dir)) { "opendir $dir" }
    try {
        return generateSequence { readdir(stream) }
            .map { it.pointed.d_name.toKString() }
            .filter { it != "." && it != ".." }
            .sorted()
            .toList()
    } finally {
        closedir(stream)
    }
}

// Never follows a symlink: a link inside the scratch directory is removed, not the directory it points at.
private fun removeTree(path: String) {
    if (PosixPathProbe.isDirectory(path) && !isSymlink(path)) {
        names(path).forEach { removeTree("$path/$it") }
        check(rmdir(path) == 0) { "rmdir $path" }
    } else {
        check(unlink(path) == 0) { "unlink $path" }
    }
}
