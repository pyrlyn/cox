package cox.target

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DiscoverTest {
    private fun names(
        kind: Kind,
        output: String,
    ): List<String> = parseListing(kind, output).map(Target::toString)

    @Test
    fun dockerPsLinesListEachContainer() {
        val out =
            """{"ID":"a1","Names":"web","State":"running","Image":"nginx"}""" + "\n" +
                """{"ID":"b2","Names":"db,linked/db","State":"running"}""" + "\n"
        assertEquals(listOf("docker:web", "docker:db"), names(Kind.Docker, out))
    }

    @Test
    fun onlyRunningVmsAreListed() {
        val lima =
            """{"name":"default","status":"Running","arch":"aarch64"}""" + "\n" +
                """{"name":"old","status":"Stopped"}""" + "\n"
        assertEquals(listOf("lima:default"), names(Kind.Lima, lima))
        val colima = """[{"name":"dev","status":"Running"},{"name":"x","status":"Stopped"}]"""
        assertEquals(listOf("colima:dev"), names(Kind.Colima, colima))
    }

    @Test
    fun garbageAndOptionLikeNamesListNothing() {
        assertTrue(names(Kind.Docker, "Cannot connect to the Docker daemon").isEmpty())
        assertTrue(names(Kind.Docker, """{"Names":"-oProxyCommand=x"}""").isEmpty())
        assertTrue(names(Kind.Lima, """{"name":"a b","status":"Running"}""").isEmpty())
        assertTrue(names(Kind.Ssh, """{"name":"h","status":"Running"}""").isEmpty())
    }

    @Test
    fun listingCommandsAreFixedAndSshHasNone() {
        val args = { kind: Kind -> assertNotNull(listing(kind, "/opt/docker", posix())).args }
        assertEquals(listOf("ps", "--format", "{{json .}}"), args(Kind.Docker))
        assertEquals(listOf("list", "--json"), args(Kind.Lima))
        assertEquals(listOf("list", "--json"), args(Kind.Colima))
        assertNull(listing(Kind.Ssh, "/opt/docker", posix()))
    }

    @Test
    fun listingEnvironmentIsScrubbedLikeAConnection() {
        val host = Host(HostOs.Posix) { if (it == "ANTHROPIC_API_KEY" || it == "HOME") "v" else null }
        val command = assertNotNull(listing(Kind.Docker, "/opt/docker", host))
        assertEquals("/opt/docker", command.program)
        assertEquals(mapOf("HOME" to "v"), command.env)
    }

    @Test
    fun oddJsonShapesAndStatusSpellingsAreHandled() {
        assertTrue(names(Kind.Docker, "42\nnull\n[1,\"x\"]\n{\"Names\":7}").isEmpty())
        assertEquals(listOf("lima:a"), names(Kind.Lima, """{"name":"a","status":"RUNNING"}"""))
        assertTrue(names(Kind.Lima, "{\"name\":\"a\",\"status\":\"runn\u0131ng\"}").isEmpty())
        val twice = """{"Names":"web"}""" + "\n" + """{"Names":"web"}"""
        assertEquals(listOf("docker:web"), names(Kind.Docker, twice))
    }
}
