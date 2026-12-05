package cox.pluginhost

/**
 * A refusal or failure of a fetch (PL§1): the message is worded for the user and may quote the URL, a revision or
 * what `git` printed, so a caller sanitizes it before printing.
 */
public class SourceRefused(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

/** Where a plugin package comes from: a local folder, an https archive or a git repository (the archive's P53). */
public sealed interface InstallSource {
    /** A package directory on this machine. */
    public class Folder(
        public val path: String,
    ) : InstallSource

    /** A `.tar.gz` at an https URL, pinned by the SHA-256 of its bytes. */
    public class Archive(
        public val url: String,
        public val sha256: String,
    ) : InstallSource

    /** A tag or a commit of a git repository, and the package's folder inside it. */
    public class Git(
        public val url: String,
        public val rev: String,
        public val path: String,
    ) : InstallSource
}

private const val GIT_PREFIX = "git+"
private const val SHA256_HEX = 64
private const val SHA1_HEX = 40
private val ARCHIVE_SCHEMES = setOf("https")
private val GIT_SCHEMES = setOf("https", "ssh", "file")
private val SCHEME = Regex("^([A-Za-z][A-Za-z0-9+.-]*)://(.+)$")
private const val REV_PUNCTUATION = "._/+-"

/**
 * What `cox plugin install <source>` names, from its four arguments, checked before a byte is fetched: a URL (anything
 * with `://`) is https and carries `--sha256`; `git+<url>` carries `--rev`; `--rev` and `--path` belong to git only.
 */
public fun parseInstallSource(
    source: String,
    sha256: String?,
    rev: String?,
    path: String?,
): InstallSource =
    when {
        source.startsWith(GIT_PREFIX) -> checkedGit(source.removePrefix(GIT_PREFIX), gitRev(sha256, rev), path ?: ".")
        rev != null || path != null -> refuse("--rev and --path apply only to a git+<url> source")
        "://" in source -> checkedArchive(source, sha256)
        sha256 != null -> refuse("--sha256 applies only to an https:// URL")
        else -> InstallSource.Folder(source)
    }

private fun gitRev(
    sha256: String?,
    rev: String?,
): String {
    if (sha256 != null) refuse("--sha256 applies only to an https:// archive URL")
    return rev ?: refuse("--rev <tag|commit> is required with git+<url>")
}

internal fun refuse(message: String): Nothing = throw SourceRefused(message)

/** An archive source whose URL is https and whose [sha256] is a whole digest, lower-cased. */
public fun checkedArchive(
    url: String,
    sha256: String?,
): InstallSource.Archive {
    checkUrl(url, ARCHIVE_SCHEMES, "a plugin URL must be https://", "")
    val hex = sha256?.lowercase() ?: refuse("--sha256 <hex> is required to install from a URL")
    val whole = hex.length == SHA256_HEX && hex.all { it in '0'..'9' || it in 'a'..'f' }
    if (!whole) refuse("--sha256 must be 64 hex digits")
    return InstallSource.Archive(url, hex)
}

/**
 * A git source whose URL is https, ssh or file, whose [rev] looks like a tag or a commit and whose [path] stays inside
 * the clone. Whether [rev] really is a tag or a commit is the clone's to find out.
 */
public fun checkedGit(
    url: String,
    rev: String,
    path: String,
): InstallSource.Git {
    checkUrl(url, GIT_SCHEMES, "the URL must be https://, ssh:// or file://", GIT_PREFIX)
    if (!isPlainRev(rev)) refuse("--rev $rev is not a tag or a commit hash")
    if (!staysInside(path)) refuse("--path $path must stay inside the clone")
    return InstallSource.Git(url, rev, path)
}

// A tag or a commit as `git` takes one from a command line: plain ASCII, no leading `-` that would be an option.
private fun isPlainRev(rev: String): Boolean {
    val plain = rev.all { (it.isLetterOrDigit() && it.code < ASCII_END) || it in REV_PUNCTUATION }
    return plain && rev.isNotEmpty() && !rev.startsWith('-') && ".." !in rev
}

/** Whether [rev] is a whole commit hash (SHA-1 or SHA-256), the one revision that need not be a tag. */
internal fun isCommitHash(rev: String): Boolean =
    (rev.length == SHA1_HEX || rev.length == SHA256_HEX) && rev.all { it in '0'..'9' || it.lowercaseChar() in 'a'..'f' }

private const val ASCII_END = 128
private const val SPACE = ' '.code
private const val DELETE = 0x7f

// Plain `http://` and `git://` are unauthenticated, and a `<transport>::<address>` helper (`ext::` runs a command)
// has no `://` after its scheme, so it never matches and never reaches `git`.
private fun checkUrl(
    url: String,
    allowed: Set<String>,
    why: String,
    shown: String,
) {
    val match = SCHEME.matchEntire(url)
    val scheme = match?.groupValues?.get(1)?.lowercase()
    val clean = url.none { it.code <= SPACE || it.code == DELETE }
    when {
        match == null || !clean -> refuse("$shown$url is not a URL")
        scheme !in allowed -> refuse("refused $shown$url: $why")
    }
}

// Every step stays below the clone: no absolute path, no `..`, no backslash that another platform reads as a separator.
private fun staysInside(path: String): Boolean =
    path.isNotEmpty() && !path.startsWith('/') && '\\' !in path && path.split('/').none { it == ".." }
