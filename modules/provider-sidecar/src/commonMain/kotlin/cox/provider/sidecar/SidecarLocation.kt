package cox.provider.sidecar

import cox.protocol.CHILD_ENV_ALLOWLIST

/** The program and arguments that start the sidecar, and the environment it gets. */
public data class SidecarCommand(
    val java: String,
    val jar: String,
    val env: Map<String, String>,
) {
    /** The arguments to [java]. */
    public val args: List<String> get() = listOf("-jar", jar)
}

/**
 * Where the sidecar's JVM and jar are. Both are looked up, never guessed: without either, [find] answers `null` and
 * the sections stay on the native wires, so a machine without Java runs cox as before.
 */
public object SidecarLocation {
    /** Set to `off`, it keeps every section on its native wire. */
    public const val SWITCH: String = "COX_SIDECAR"

    /** The `java` to run, ahead of `JAVA_HOME` and `PATH`. */
    public const val JAVA: String = "COX_SIDECAR_JAVA"

    /** The jar to run, ahead of the one in the cox home. */
    public const val JAR: String = "COX_SIDECAR_JAR"

    /** The jar's name in `<cox home>/sidecar/`. */
    public const val JAR_NAME: String = "cox-provider-sidecar.jar"

    // Without these a JVM on Windows cannot open a socket or a temporary file.
    private val WINDOWS_ENV = listOf("SystemRoot", "SystemDrive", "TEMP", "TMP", "USERPROFILE", "PATHEXT")

    /**
     * The sidecar of this machine, or `null` when it is switched off or a part of it is missing. [home] is the cox
     * home, [exists] says whether a file is there, [windows] picks the separators and the program's name.
     */
    public fun find(
        environment: Map<String, String>,
        home: String,
        exists: (String) -> Boolean,
        windows: Boolean,
    ): SidecarCommand? {
        val separator = if (windows) "\\" else "/"
        val jar = environment.set(JAR) ?: listOf(home, "sidecar", JAR_NAME).joinToString(separator)
        val java = java(environment, exists, windows)
        val passed = if (windows) CHILD_ENV_ALLOWLIST + WINDOWS_ENV else CHILD_ENV_ALLOWLIST
        val off = environment[SWITCH] == "off"
        return java
            ?.takeIf { !off && exists(jar) }
            ?.let { SidecarCommand(it, jar, environment.filterKeys { key -> key in passed }) }
    }

    private fun java(
        environment: Map<String, String>,
        exists: (String) -> Boolean,
        windows: Boolean,
    ): String? {
        val program = if (windows) "java.exe" else "java"
        val separator = if (windows) "\\" else "/"
        val home = environment.set("JAVA_HOME")?.let { listOf(it, "bin", program).joinToString(separator) }
        val path =
            environment
                .set("PATH")
                ?.split(if (windows) ";" else ":")
                .orEmpty()
                .filter { it.isNotEmpty() }
                .map { "$it$separator$program" }
        return environment.set(JAVA) ?: (listOfNotNull(home) + path).firstOrNull(exists)
    }

    private fun Map<String, String>.set(key: String): String? = get(key)?.takeIf { it.isNotEmpty() }
}
