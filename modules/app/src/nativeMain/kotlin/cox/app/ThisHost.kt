package cox.app

import kotlin.experimental.ExperimentalNativeApi

/**
 * What `hello` answers on this machine: [cox]'s version, the system and processor as Rust's `std::env::consts` name
 * them (the names a client of the archive's server already checks), and the [sandbox] backend's name, if any.
 */
@OptIn(ExperimentalNativeApi::class)
public fun thisHost(
    cox: String,
    sandbox: String?,
): HostInfo {
    val os =
        when (Platform.osFamily) {
            OsFamily.MACOSX -> "macos"
            OsFamily.LINUX -> "linux"
            OsFamily.WINDOWS -> "windows"
            else -> Platform.osFamily.name.lowercase()
        }
    val arch =
        when (Platform.cpuArchitecture) {
            CpuArchitecture.ARM64 -> "aarch64"
            CpuArchitecture.X64 -> "x86_64"
            else -> Platform.cpuArchitecture.name.lowercase()
        }
    return HostInfo(WIRE_VERSION, cox, os, arch, sandbox)
}
