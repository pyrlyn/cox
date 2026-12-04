package cox.sandbox

import cox.protocol.LinuxBackend

/** What confines shell commands on this host. */
public enum class Backend(
    /** The name `doctor` and the status line print. */
    public val id: String,
) {
    /** macOS `sandbox-exec` profiles. */
    SEATBELT("seatbelt"),

    /** bubblewrap namespaces and bind mounts. */
    BWRAP("bwrap"),

    /** Landlock rules plus a seccomp network filter, applied in the child between fork and exec. */
    LANDLOCK("landlock"),
}

/** The operating system the guards run on, as the platform reports it. */
public enum class HostOs {
    /** macOS. */
    MACOS,

    /** Linux. */
    LINUX,

    /** Windows: nothing confines commands there yet. */
    WINDOWS,

    /** Anything else. */
    OTHER,
}

/** The host facts that pick a [Backend]; the platform probes them, at most once per process for the costly ones. */
public interface HostProbe {
    /** The system this process runs on. */
    public val os: HostOs

    /** Whether `/usr/bin/sandbox-exec` is a file; it is not looked up on `PATH`. */
    public fun sandboxExecInstalled(): Boolean

    /**
     * Whether `bwrap` ran the probe argv (the namespaces every real argv uses, then `/bin/true`) successfully. A
     * binary on `PATH` is not enough: Docker, hardened kernels and Ubuntu's AppArmor all refuse unprivileged user
     * namespaces.
     */
    public fun bwrapWorks(): Boolean

    /** Whether the kernel has Landlock at all (its ABI version probe answers above zero). */
    public fun landlockSupported(): Boolean

    /** The temp directory (`$TMPDIR`, else `/tmp`): every command may write there in every mode. */
    public fun tempDir(): String
}

/**
 * The backend that will confine commands on [host], or null when nothing will: Windows, [LinuxBackend.NONE], or a
 * Linux host with neither working namespaces nor Landlock. The session turns null into a security notice and asks
 * before every command instead of only on failure.
 */
public fun backend(
    host: HostProbe,
    linux: LinuxBackend,
): Backend? =
    when (host.os) {
        HostOs.MACOS -> Backend.SEATBELT.takeIf { host.sandboxExecInstalled() }
        HostOs.LINUX -> linuxBackend(host, linux)
        HostOs.WINDOWS, HostOs.OTHER -> null
    }

private fun linuxBackend(
    host: HostProbe,
    linux: LinuxBackend,
): Backend? =
    when (linux) {
        LinuxBackend.NONE -> {
            null
        }

        LinuxBackend.BWRAP -> {
            Backend.BWRAP.takeIf { host.bwrapWorks() }
        }

        LinuxBackend.LANDLOCK -> {
            Backend.LANDLOCK.takeIf { host.landlockSupported() }
        }

        LinuxBackend.AUTO -> {
            when {
                host.bwrapWorks() -> Backend.BWRAP
                host.landlockSupported() -> Backend.LANDLOCK
                else -> null
            }
        }
    }
