package cox.target

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

class TargetTest {
    @Test
    fun targetRoundTripsThroughItsString() {
        for (text in listOf(
            "ssh:devbox",
            "ssh:devbox:2222",
            "ssh:me@devbox.local",
            "ssh:[::1]",
            "docker:web-1",
            "lima:default",
            "colima:dev",
        )) {
            assertEquals(text, Target.parse(text).toString())
        }
        val target = Target.parse("ssh:devbox:2222")
        assertEquals(Kind.Ssh, target.kind)
        assertEquals("devbox:2222", target.name)
    }

    @Test
    fun unknownKindIsRefused() {
        for (text in listOf("", "devbox", "podman:x", ":x", "SSH:x")) {
            assertFailsWith<TargetException.UnknownKind>("\"$text\" was accepted") { Target.parse(text) }
        }
    }

    @Test
    fun nameThatReadsAsAnOptionIsRefused() {
        for (kind in listOf("ssh", "docker", "lima", "colima")) {
            for (name in listOf("-oProxyCommand=touch /tmp/x", "-p22", "", "dev box", "dev\nbox", "a\u0007")) {
                assertFailsWith<TargetException.BadName>("\"$kind:$name\" was accepted") { Target.parse("$kind:$name") }
            }
        }
        assertFailsWith<TargetException.BadName> { checkName("dev box") }
        checkName("devbox")
    }

    @Test
    fun tokenWithShellMetacharactersIsRefused() {
        for (token in listOf(
            "",
            "a b",
            "a'b",
            "a\"b",
            "a`b",
            "\$HOME",
            "a;b",
            "a&b",
            "a|b",
            "a<b",
            "a>b",
            "(a)",
            "a*",
            "a?",
            "[a]",
            "{a}",
            "~",
            "50%",
            "a!",
            "#a",
            "a\nb",
            "caf\u00e9",
        )) {
            assertFailsWith<TargetException.BadToken>("\"$token\" was accepted") { checkToken(token) }
        }
        for (token in listOf("cox", "app-server", "--stdio", "/usr/bin/cox", "C:\\cox\\cox.exe", "a=b,c@d+e_f.g")) {
            checkToken(token)
        }
    }

    @Test
    fun unicodeWhitespaceInANameIsRefused() {
        // Rust's is_whitespace covers the no-break space and the ideographic space too.
        for (name in listOf("a\u00a0b", "a\u3000b", "a\u2028b")) {
            assertFailsWith<TargetException.BadName>("\"$name\" was accepted") { checkName(name) }
        }
    }

    @Test
    fun parsedKindsKeepTheirName() {
        assertIs<Target.Docker>(Target.parse("docker:web"))
        assertEquals(Target.Lima("default"), Target.parse("lima:default"))
        assertEquals(Target.Colima("dev"), Target.parse("colima:dev"))
    }
}
