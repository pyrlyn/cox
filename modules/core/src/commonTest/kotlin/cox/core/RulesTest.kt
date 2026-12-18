package cox.core

import cox.protocol.CallId
import cox.protocol.Risk
import cox.protocol.ToolCall
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The rule grammar on its own, without a decision order around it. */
class RulesTest {
    private fun rule(text: String): Rule = Rule.parse(text, RULE_HOME, RULE_CWD)

    @Test
    fun theRuleGrammarMatchesClaudeCodeForms() {
        assertTrue(rule("Bash").matches("bash", "anything"))
        assertTrue(rule("Bash(npm run test:*)").matches("bash", "npm run test -- --watch"))
        assertTrue(rule("Bash(npm run test:*)").matches("bash", "npm run test"))
        assertFalse(rule("Bash(npm run test:*)").matches("bash", "npm run tests"))
        assertTrue(rule("Bash(rm -rf /*)").matches("bash", "rm -rf /*"))
        assertFalse(rule("Bash(rm -rf /*)").matches("bash", "rm -rf /tmp"))
        assertTrue(rule("Read(~/.ssh/**)").matches("read", "/home/u/.ssh/id_rsa"))
        assertTrue(rule("Edit(src/**)").matches("edit", "/repo/src/a.rs"))
        assertTrue(rule("Edit(src/**)").matches("edit", "src/a.rs"))
        assertFalse(rule("Edit(src/**)").matches("write", "src/a.rs"))
        assertTrue(rule("Edit(src/**)").matches("rename_symbol", "/repo/src/a.rs"))
        assertTrue(rule("rename_symbol(src/**)").matches("edit", "src/a.rs"))
        assertTrue(rule("WebFetch(domain:example.com)").matches("web_fetch", "https://api.example.com/x"))
        assertFalse(rule("WebFetch(domain:example.com)").matches("web_fetch", "https://example.com.evil/x"))
        assertTrue(rule("mcp__gh__*").matches("mcp__gh__issues", ""))
        assertFalse(rule("mcp__gh__*").matches("mcp__slack__post", ""))
        assertTrue(rule("mcp__gh__issues").matches("mcp__gh__issues", ""))
        assertTrue(rule("read").matches("Read", "/x"))
        assertFailsWith<RuleException> { Rule.parse("Bash(", null, "/") }
        assertFailsWith<RuleException> { Rule.parse("", null, "/") }
    }

    @Test
    fun cloudAgentRulesTakeABareToolOrOneRepository() {
        assertTrue(rule("CloudAgent").matches("cloud_agent", "acme/widgets"))
        assertTrue(rule("CloudAgent(Acme/Widgets)").matches("cloud_agent", "acme/widgets"))
        assertFalse(rule("CloudAgent(acme/widgets)").matches("cloud_agent", "acme/other"))
        assertTrue(rule("CloudAgent(acme/widgets)").isExact)
        assertFalse(rule("CloudAgent").isExact)
        val bad =
            listOf(
                "CloudAgent(acme)",
                "CloudAgent(acme/widgets/x)",
                "CloudAgent(acme/..)",
                "CloudAgent(acme/wid gets)",
                "CloudAgent(acme/:*)",
                "CloudAgent(domain:github.com)",
            )
        for (text in bad) assertFailsWith<RuleException>(text) { Rule.parse(text, null, "/") }
    }

    @Test
    fun aRuleKeepsItsTextAndReadsItsSubjectKind() {
        val prefix = rule("  Bash( git status :* )  ")
        assertEquals("Bash( git status :* )", prefix.raw)
        assertEquals(Subject.Prefix("git status"), prefix.subject)
        assertEquals(Subject.Domain("example.com"), rule("WebFetch(domain: Example.COM )").subject)
        assertEquals(Subject.Any, rule("Bash()").subject)
        assertEquals(Subject.Exact("ls"), rule("Bash(ls)").subject)
        assertTrue(rule("Read(~/.ssh/**)").isReadPathRule)
        assertFalse(rule("Read").isReadPathRule)
        assertFalse(rule("Edit(src/**)").isReadPathRule)
        // A broken glob is a broken rule, with the matcher's own reason.
        val error = assertFailsWith<RuleException> { rule("Read([z-a])") }
        assertEquals("error parsing glob '[z-a]': invalid range; 'z' > 'a'", error.message)
    }

    @Test
    fun aPathRuleIsExpandedAndAnchoredAsTheArchiveDid() {
        // Without a home, `~/` stays as written and matches nothing absolute.
        val noHome = Rule.parse("Read(~/.ssh/**)", null, RULE_CWD)
        assertFalse(noHome.coversFile("/home/u/.ssh/id_rsa"))
        assertTrue(noHome.coversFile("~/.ssh/id_rsa"))
        // An absolute pattern is not also tried under the working directory.
        assertFalse(rule("Read(/etc/**)").coversFile("/repo/etc/passwd"))
        // A home that ends in a slash joins without doubling it; `~//x` is absolute and replaces the home.
        assertTrue(Rule.parse("Read(~/.aws/**)", "/home/u/", RULE_CWD).coversFile("/home/u/.aws/credentials"))
        assertTrue(rule("Read(~//etc/**)").coversFile("/etc/passwd"))
        // Only path rules can answer for a file.
        assertFalse(rule("Bash(cat:*)").coversFile("/repo/x"))
    }

    @Test
    fun aDomainIsTheHostWithoutUserInfoOrPort() {
        assertEquals("example.com", RuleText.host("https://user:pw@Example.COM:8443/a?b#c"))
        assertEquals("example.com", RuleText.host("example.com/path"))
        assertNull(RuleText.host("https:///path"))
        assertTrue(rule("WebFetch(domain:example.com)").matches("WebFetch", "http://example.com"))
        assertFalse(rule("WebFetch(domain:example.com)").matches("web_fetch", "https://notexample.com"))
    }

    @Test
    fun aGithubRepositoryIsAStrictOwnerAndName() {
        assertTrue(CloudAgent.isGithubRepo("acme/widgets"))
        assertTrue(CloudAgent.isGithubRepo("a-1/w_x.y"))
        assertTrue(CloudAgent.isGithubRepo("o".repeat(39) + "/" + "r".repeat(100)))
        for (bad in listOf(
            "",
            "acme",
            "/w",
            "acme/",
            "o".repeat(40) + "/w",
            "a/" + "r".repeat(101),
            "a_b/w",
            "a/.",
            "a/..",
            "a/b/c",
            "ä/w",
        )) {
            assertFalse(CloudAgent.isGithubRepo(bad), bad)
        }
    }

    @Test
    fun aCommandTokenResolvesToTheFileItNames() {
        fun path(
            token: String,
            cwd: String = RULE_CWD,
        ): String? = RulePaths.tokenPath(token, RULE_HOME, cwd)

        assertEquals("/home/u/.ssh/id", path("'~/.ssh/id'"))
        assertEquals("/repo/a.rs", path("a.rs;"))
        assertEquals("/home/u/.ssh/id_rsa", path("../.ssh/id_rsa", "/home/u/project"))
        assertEquals("/", path("/../.."))
        assertEquals("/repo/cat", path("cat"))
        assertNull(path("-n"))
        assertNull(path("&&"))
        assertNull(RulePaths.tokenPath("~/.ssh/id", null, RULE_CWD), "no home, nothing to compare")
        assertNull(RulePaths.tokenPath("x", RULE_HOME, "relative"), "a relative cwd cannot be compared")
    }

    @Test
    fun readPathGuardCatchesFlagAndKeyValuePathOperands() {
        val guard = ReadPathGuard(listOf(Rule.parse("Read(~/.ssh/**)", RULE_HOME, RULE_CWD)), RULE_HOME, RULE_CWD)
        for (subject in listOf(
            "dd if=~/.ssh/id_rsa",
            "grep --file=~/.ssh/id_rsa needle",
            "tar --file=/home/u/.ssh/id_rsa -tf -",
        )) {
            val call =
                ToolCall(CallId("01ARZ3NDEKTSV4RRFFQ69G5FAV"), "Bash", JsonObject(emptyMap()), Risk.READ_ONLY, subject)
            assertEquals("Read(~/.ssh/**)", guard.denied(call), subject)
        }
    }
}
