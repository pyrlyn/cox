package cox.glob

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The matcher against the default-option rows of the `globset` crate's own tables. */
class GlobTest {
    private fun tokens(pattern: String): List<Token> = Parser(pattern).parse()

    private fun lit(text: String): List<Token> = text.map { Token.Literal(it.toString()) }

    private fun cls(vararg ranges: Pair<Char, Char>): Token.Class =
        Token.Class(false, ranges.map { (a, b) -> a.toString() to b.toString() })

    private fun ncls(vararg ranges: Pair<Char, Char>): Token.Class = cls(*ranges).copy(negated = true)

    @Test
    fun patternsParseIntoTheSameTokensAsTheCrate() {
        val rows =
            listOf(
                "a" to lit("a"),
                "ab" to lit("ab"),
                "?" to listOf(Token.One),
                "a?b" to listOf(Token.Literal("a"), Token.One, Token.Literal("b")),
                "*" to listOf(Token.Star),
                "a*b" to listOf(Token.Literal("a"), Token.Star, Token.Literal("b")),
                "*a*b*" to listOf(Token.Star, Token.Literal("a"), Token.Star, Token.Literal("b"), Token.Star),
                "**" to listOf(Token.RecursivePrefix),
                "**/" to listOf(Token.RecursivePrefix),
                "/**" to listOf(Token.RecursiveSuffix),
                "/**/" to listOf(Token.RecursiveMiddle),
                "a/**/b" to listOf(Token.Literal("a"), Token.RecursiveMiddle, Token.Literal("b")),
                "[a]" to listOf(cls('a' to 'a')),
                "[!a]" to listOf(ncls('a' to 'a')),
                "[a-z]" to listOf(cls('a' to 'z')),
                "[!a-z]" to listOf(ncls('a' to 'z')),
                "[-]" to listOf(cls('-' to '-')),
                "[]]" to listOf(cls(']' to ']')),
                "[*]" to listOf(cls('*' to '*')),
                "[!!]" to listOf(ncls('!' to '!')),
                "[a-]" to listOf(cls('a' to 'a', '-' to '-')),
                "[-a-z]" to listOf(cls('-' to '-', 'a' to 'z')),
                "[a-z-]" to listOf(cls('a' to 'z', '-' to '-')),
                "[-a-z-]" to listOf(cls('-' to '-', 'a' to 'z', '-' to '-')),
                "[]-z]" to listOf(cls(']' to 'z')),
                "[--z]" to listOf(cls('-' to 'z')),
                "[ --]" to listOf(cls(' ' to '-')),
                "[0-9a-z]" to listOf(cls('0' to '9', 'a' to 'z')),
                "[a-z0-9]" to listOf(cls('a' to 'z', '0' to '9')),
                "[!0-9a-z]" to listOf(ncls('0' to '9', 'a' to 'z')),
                "[!a-z0-9]" to listOf(ncls('a' to 'z', '0' to '9')),
                "[^a]" to listOf(ncls('a' to 'a')),
                "[^a-z]" to listOf(ncls('a' to 'z')),
                // The regex rows: repeated recursive components fold into one.
                "**/**" to listOf(Token.RecursivePrefix),
                "**/**/*" to listOf(Token.RecursivePrefix, Token.Star),
                "a/**/**" to listOf(Token.Literal("a"), Token.RecursiveSuffix),
                "a/**/**/b" to listOf(Token.Literal("a"), Token.RecursiveMiddle, Token.Literal("b")),
                "a**" to listOf(Token.Literal("a"), Token.Star, Token.Star),
                "**a" to listOf(Token.Star, Token.Star, Token.Literal("a")),
                "/a**b" to lit("/a") + listOf(Token.Star, Token.Star, Token.Literal("b")),
            )
        for ((pattern, expected) in rows) assertEquals(expected, tokens(pattern), pattern)
    }

    @Test
    fun malformedPatternsAreRejectedWithTheCrateMessage() {
        val rows =
            listOf(
                "[" to "unclosed character class; missing ']'",
                "[]" to "unclosed character class; missing ']'",
                "[!" to "unclosed character class; missing ']'",
                "[!]" to "unclosed character class; missing ']'",
                "[z-a]" to "invalid range; 'z' > 'a'",
                "[z--]" to "invalid range; 'z' > '-'",
                "{a,b" to "unclosed alternate group; missing '}' (maybe escape '{' with '[{]'?)",
                "{a,{b,c}" to "unclosed alternate group; missing '}' (maybe escape '{' with '[{]'?)",
                "a,b}" to "unopened alternate group; missing '{' (maybe escape '}' with '[}]'?)",
                "{a,b}}" to "unopened alternate group; missing '{' (maybe escape '}' with '[}]'?)",
                "a\\" to "dangling '\\'",
            )
        for ((pattern, reason) in rows) {
            val error = assertFailsWith<GlobException>(pattern) { Glob.compile(pattern) }
            assertEquals(reason, error.reason, pattern)
            assertEquals("error parsing glob '$pattern': $reason", error.message)
        }
    }

    @Test
    fun theCrateMatchRowsForStarsMatch() {
        val rows =
            listOf(
                "a" to "a",
                "a*b" to "a_b",
                "a*b*c" to "abc",
                "a*b*c" to "a_b_c",
                "a*b*c" to "a___b___c",
                "abc*abc*abc" to "abcabcabcabcabcabcabc",
                "a*a*a*a*a*a*a*a*a" to "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                "a*b[xyz]c*d" to "abxcdbxcddd",
                "*.rs" to ".rs",
                "☃" to "☃",
                "some/**/needle.txt" to "some/needle.txt",
                "some/**/needle.txt" to "some/one/needle.txt",
                "some/**/needle.txt" to "some/one/two/needle.txt",
                "some/**/needle.txt" to "some/other/needle.txt",
                "**" to "abcde",
                "**" to "",
                "**" to ".asdf",
                "**" to "/x/.asdf",
                "some/**/**/needle.txt" to "some/needle.txt",
                "some/**/**/needle.txt" to "some/one/needle.txt",
                "some/**/**/needle.txt" to "some/one/two/needle.txt",
                "some/**/**/needle.txt" to "some/other/needle.txt",
                "**/test" to "one/two/test",
                "**/test" to "one/test",
                "**/test" to "test",
                "/**/test" to "/one/two/test",
                "/**/test" to "/one/test",
                "/**/test" to "/test",
                "**/.*" to ".abc",
                "**/.*" to "abc/.abc",
                "**/foo/bar" to "foo/bar",
                ".*/**" to ".abc/abc",
                "test/**" to "test/",
                "test/**" to "test/one",
                "test/**" to "test/one/two",
                "some/*/needle.txt" to "some/one/needle.txt",
            )
        for ((pattern, path) in rows) assertTrue(Glob.compile(pattern).matches(path), "$pattern ~ $path")
    }

    @Test
    fun theCrateMatchRowsForClassesAndAlternativesMatch() {
        val rows =
            listOf(
                "a[0-9]b" to "a0b",
                "a[0-9]b" to "a9b",
                "a[!0-9]b" to "a_b",
                "[a-z123]" to "1",
                "[1a-z23]" to "1",
                "[123a-z]" to "1",
                "[abc-]" to "-",
                "[-abc]" to "-",
                "[-a-c]" to "b",
                "[a-c-]" to "b",
                "[-]" to "-",
                "a[^0-9]b" to "a_b",
                "*hello.txt" to "hello.txt",
                "*hello.txt" to "gareth_says_hello.txt",
                "*hello.txt" to "some/path/to/hello.txt",
                "*hello.txt" to "some\\path\\to\\hello.txt",
                "*hello.txt" to "/an/absolute/path/to/hello.txt",
                "*some/path/to/hello.txt" to "some/path/to/hello.txt",
                "*some/path/to/hello.txt" to "a/bigger/some/path/to/hello.txt",
                "_[[]_[]]_[?]_[*]_!_" to "_[_]_?_*_!_",
                "a,b" to "a,b",
                "," to ",",
                "{a,b}" to "a",
                "{a,b}" to "b",
                "{**/src/**,foo}" to "abc/src/bar",
                "{**/src/**,foo}" to "foo",
                "{[}],foo}" to "}",
                "{foo}" to "foo",
                "{}" to "",
                "{,}" to "",
                "{*.foo,*.bar,*.wat}" to "test.foo",
                "{*.foo,*.bar,*.wat}" to "test.bar",
                "{*.foo,*.bar,*.wat}" to "test.wat",
                "foo{,.txt}" to "foo.txt",
                "{a,b{c,d}}" to "bc",
                "{a,b{c,d}}" to "bd",
                "{a,b{c,d}}" to "a",
                // Backslash escapes are on by default.
                "\\[" to "[",
                "\\?" to "?",
                "\\*" to "*",
                "\\a" to "a",
            )
        for ((pattern, path) in rows) assertTrue(Glob.compile(pattern).matches(path), "$pattern ~ $path")
    }

    @Test
    fun theCrateNonMatchRowsDoNotMatch() {
        val rows =
            listOf(
                "foo{,.txt}" to "foo",
                "a*b*c" to "abcd",
                "abc*abc*abc" to "abcabcabcabcabcabcabca",
                "some/**/needle.txt" to "some/other/notthis.txt",
                "some/**/**/needle.txt" to "some/other/notthis.txt",
                "/**/test" to "test",
                "/**/test" to "/one/notthis",
                "/**/test" to "/notthis",
                "**/.*" to "ab.c",
                "**/.*" to "abc/ab.c",
                ".*/**" to "a.bc",
                ".*/**" to "abc/a.bc",
                "a[0-9]b" to "a_b",
                "a[!0-9]b" to "a0b",
                "a[!0-9]b" to "a9b",
                "[!-]" to "-",
                "*hello.txt" to "hello.txt-and-then-some",
                "*hello.txt" to "goodbye.txt",
                "*some/path/to/hello.txt" to "some/path/to/hello.txt-and-then-some",
                "*some/path/to/hello.txt" to "some/other/path/to/hello.txt",
                "a" to "foo/a",
                "./foo" to "foo",
                "**/foo" to "foofoo",
                "**/foo/bar" to "foofoo/bar",
                "/*.c" to "mozilla-sha1/sha1.c",
                "a[^0-9]b" to "a0b",
                "a[^0-9]b" to "a9b",
                "[^-]" to "-",
                "some/*/needle.txt" to "some/needle.txt",
                ".*/**" to ".abc",
                "foo/**" to "foo",
            )
        for ((pattern, path) in rows) assertFalse(Glob.compile(pattern).matches(path), "$pattern !~ $path")
    }

    @Test
    fun starsAndQuestionMarksCrossSlashesAndMatchBytes() {
        // Without a literal separator a star spans directories: this is how `Bash(rm -rf /*)` and path rules read.
        assertTrue(Glob.compile("/home/*").matches("/home/u/.ssh/id_rsa"))
        assertTrue(Glob.compile("a?b").matches("a/b"))
        // The archive matched bytes, so one question mark is one byte of a multi-byte character.
        assertFalse(Glob.compile("?").matches("é"))
        assertTrue(Glob.compile("??").matches("é"))
        // A class of a multi-byte character takes any one of its bytes.
        assertFalse(Glob.compile("[é]").matches("é"))
        assertTrue(Glob.compile("[é][é]").matches("é"))
        assertTrue(Glob.compile("[a-é]").matches("b"))
        assertTrue(Glob.compile("[é-ü][é-ü]").matches("ü"))
        assertFalse(Glob.compile("A").matches("a"), "case sensitive")
        assertTrue(Glob.compile("a\nb").matches("a\nb"))
        assertTrue(Glob.compile("a*b").matches("a\nb"), "a star crosses a newline")
    }

    @Test
    fun aHostilePatternStaysLinear() {
        val pattern = "a*".repeat(50) + "b"
        assertFalse(Glob.compile(pattern).matches("a".repeat(5000)))
    }

    @Test
    fun theOriginalTextIsKept() {
        assertEquals("src/**", Glob.compile("src/**").pattern)
        assertEquals("src/**", Glob.compile("src/**").toString())
    }
}
