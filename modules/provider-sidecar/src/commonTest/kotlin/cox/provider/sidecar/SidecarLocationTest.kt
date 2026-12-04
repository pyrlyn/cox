package cox.provider.sidecar

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

private const val JAR = "/h/.cox/sidecar/cox-provider-sidecar.jar"

class SidecarLocationTest {
    private fun find(
        environment: Map<String, String>,
        files: Set<String>,
        windows: Boolean = false,
        home: String = "/h/.cox",
    ): SidecarCommand? = SidecarLocation.find(environment, home, { it in files }, windows)

    @Test
    fun theJarInTheCoxHomeRunsOnTheJavaOfJavaHome() {
        val command = find(mapOf("JAVA_HOME" to "/jdk", "PATH" to "/usr/bin"), setOf("/jdk/bin/java", JAR))
        assertEquals("/jdk/bin/java", command?.java)
        assertEquals(listOf("-jar", JAR), command?.args)
    }

    @Test
    fun withoutJavaHomeTheFirstJavaOnThePathRuns() {
        val command = find(mapOf("PATH" to "/a:/b:/c"), setOf("/b/java", "/c/java", JAR))
        assertEquals("/b/java", command?.java)
    }

    @Test
    fun theOverridesWin() {
        val environment =
            mapOf("COX_SIDECAR_JAVA" to "/x/java", "COX_SIDECAR_JAR" to "/x/s.jar", "JAVA_HOME" to "/jdk")
        val command = find(environment, setOf("/jdk/bin/java", "/x/s.jar", JAR))
        assertEquals("/x/java", command?.java)
        assertEquals("/x/s.jar", command?.jar)
    }

    @Test
    fun withoutJavaOrTheJarTheNativeWiresStay() {
        assertNull(find(mapOf("PATH" to "/usr/bin"), setOf(JAR)))
        assertNull(find(mapOf("JAVA_HOME" to "/jdk"), setOf("/jdk/bin/java")))
    }

    @Test
    fun switchedOffItIsNeverFound() {
        val environment = mapOf("COX_SIDECAR" to "off", "JAVA_HOME" to "/jdk")
        assertNull(find(environment, setOf("/jdk/bin/java", JAR)))
    }

    @Test
    fun theSidecarGetsTheAllowlistAndNoKeys() {
        val environment =
            mapOf("JAVA_HOME" to "/jdk", "HOME" to "/h", "ANTHROPIC_API_KEY" to "secret", "PATH" to "/usr/bin")
        val command = find(environment, setOf("/jdk/bin/java", JAR))
        assertEquals(mapOf("HOME" to "/h", "PATH" to "/usr/bin"), command?.env)
    }

    @Test
    fun onWindowsTheProgramIsJavaExeAndTheSystemRootPasses() {
        val environment =
            mapOf("PATH" to "C:\\a;C:\\jdk\\bin", "SystemRoot" to "C:\\Windows", "OPENAI_API_KEY" to "secret")
        val jar = "C:\\u\\.cox\\sidecar\\cox-provider-sidecar.jar"
        val command = find(environment, setOf("C:\\jdk\\bin\\java.exe", jar), windows = true, home = "C:\\u\\.cox")
        assertEquals("C:\\jdk\\bin\\java.exe", command?.java)
        assertEquals(setOf("PATH", "SystemRoot"), command?.env?.keys)
    }
}
