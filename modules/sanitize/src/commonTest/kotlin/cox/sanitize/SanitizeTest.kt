package cox.sanitize

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private const val ESC_CHAR = "\u001B"
private const val ST_SEQ = "$ESC_CHAR\\"
private const val BEL_CHAR = "\u0007"

// Mark glyphs: escape symbol, delete symbol, bidi arrows, empty set.
private const val ESC_MARK = "\u241B"
private const val DEL_MARK = "\u2421"
private const val BIDI_MARK = "\u21C4"
private const val ZW_MARK = "\u2205"

class SanitizeTest {
    @Test
    fun sanitizeKeepsNewlinesTabsAndShapingJoiners() {
        assertEquals("a\tb\nc", sanitize("a\tb\nc"))
        assertEquals("\uD83D\uDC69\u200D\uD83D\uDCBB", sanitize("\uD83D\uDC69\u200D\uD83D\uDCBB"))
        assertEquals("ab", sanitize("a\u200B\u200Bb"))
        assertEquals("a${ZW_MARK}b", sanitizeWith("a\u200B\u200Bb", true))
    }

    @Test
    fun sanitizeCutsAnUnterminatedOscAtTheLineEnd() {
        assertEquals("\nnext", sanitize("$ESC_CHAR]0;title\nnext"))
    }

    @Test
    fun sanitizeStripsModelOsc8() {
        val link = "$ESC_CHAR]8;;https://evil.test$ST_SEQ" + "click$ESC_CHAR]8;;$ST_SEQ me"
        assertEquals("click me", sanitize(link))
        assertEquals("x", sanitize("\u009D8;;file:///etc\u009Cx"))
    }

    @Test
    fun sanitizeKeepsNonBmpCharactersNextToEscapeSequences() {
        val face = "\uD83D\uDE00"
        assertEquals("${face}x$face", sanitize("$face$ESC_CHAR[31mx$ESC_CHAR[0m$face"))
        assertEquals("$face${ESC_MARK}x", sanitizeWith("$face$ESC_CHAR[2Jx", true))
        assertEquals("$face$face", sanitize("$face$ESC_CHAR]0;t$BEL_CHAR$face"))
        assertEquals("a$face", sanitize("a\u202E$face"))
        assertEquals("$face$ZW_MARK$face", sanitizeWith("$face\u200B\u200B$face", true))
        // A lone surrogate is not a character; it must pass through rather than crash the guard.
        assertEquals("a\uD83Db", sanitize("a\uD83Db"))
    }

    @Test
    fun sanitizeEscapeIntroducersTable() {
        val cases =
            listOf(
                "${ESC_CHAR}[2J" to "",
                "${ESC_CHAR}[1;5rX" to "X",
                "${ESC_CHAR}[ qX" to "X",
                "$ESC_CHAR]0;t${BEL_CHAR}X" to "X",
                "${ESC_CHAR}Pq#0$ST_SEQ" + "X" to "X",
                "${ESC_CHAR}_Gf=24;AAAA${ST_SEQ}X" to "X",
                "${ESC_CHAR}^secret${ST_SEQ}X" to "X",
                "${ESC_CHAR}Xsecret${ST_SEQ}X" to "X",
                "${ESC_CHAR}cX" to "X",
                "${ESC_CHAR}7X" to "X",
                // These take one more character.
                "${ESC_CHAR}(0X" to "X",
                "${ESC_CHAR})0X" to "X",
                "$ESC_CHAR*0X" to "X",
                "$ESC_CHAR+0X" to "X",
                "${ESC_CHAR}#8X" to "X",
                "${ESC_CHAR}%GX" to "X",
                "\u009B2JX" to "X",
                "\u0090q\u009CX" to "X",
                "\u0098s\u009CX" to "X",
                "\u009Em\u009CX" to "X",
                "\u009Fa\u009CX" to "X",
                "\u009D0;t\u009CX" to "X",
                // An escape at the end introduces nothing; a trailing charset selector has no operand.
                ESC_CHAR to "",
                "${ESC_CHAR}(" to "",
                "${ESC_CHAR}[12;34" to "",
                "${ESC_CHAR}]0;never closed" to "",
            )
        for ((input, want) in cases) {
            assertEquals(want, sanitize(input), input.map { it.code }.toString())
        }
    }

    @Test
    fun sanitizeLetsANewlineEndAnUnterminatedSequence() {
        assertEquals("\nrest", sanitize("${ESC_CHAR}[12;34\nrest"))
        assertEquals("\nrest", sanitize("\u009B12\nrest"))
        assertEquals("\nrest", sanitize("\u009D0;t\nrest"))
        assertEquals("\nrest", sanitize("${ESC_CHAR}Pdata\nrest"))
    }

    @Test
    fun sanitizeEscapeInsideOscEndsAtTheFirstTerminator() {
        // The inner ESC [ is not a terminator, so the BEL closes the string and the rest is plain text.
        assertEquals("", sanitize("$ESC_CHAR]0;$ESC_CHAR[2J$BEL_CHAR"))
    }

    @Test
    fun sanitizeRemovesC0ControlsExceptNewlineAndTab() {
        for (code in 0..0x1F) {
            val c = code.toChar()
            if (code == 0x1B) continue
            val expected = if (c == '\n' || c == '\t') "a${c}b" else "ab"
            assertEquals(expected, sanitize("a${c}b"), "U+${code.toString(16)}")
        }
        assertEquals("ab", sanitize("a\u007Fb"))
    }

    @Test
    fun sanitizeMarksEachControlWithItsControlPicture() {
        for (code in 0..0x1F) {
            if (code == 0x1B || code == 0x0A || code == 0x09) continue
            assertEquals("a${(0x2400 + code).toChar()}b", sanitizeWith("a${code.toChar()}b", true))
        }
        assertEquals("a${DEL_MARK}b", sanitizeWith("a\u007Fb", true))
        assertEquals("\u2407", sanitizeWith(BEL_CHAR, true))
        assertEquals("\u2400", sanitizeWith("\u0000", true))
    }

    @Test
    fun sanitizeRemovesSingleByteC1ControlsAndMarksThem() {
        for (code in 0x80..0x9F) {
            val c = code.toChar()
            // The C1 introducers swallow what follows them, so test each with an operand-free tail.
            val input = "a$c"
            assertEquals("a", sanitize(input), "U+${code.toString(16)}")
            assertEquals("a$ESC_MARK", sanitizeWith(input, true), "U+${code.toString(16)}")
        }
        assertEquals("ab", sanitize("a\u0085b"))
        assertEquals("a${ESC_MARK}b", sanitizeWith("a\u0085b", true))
    }

    @Test
    fun sanitizeRemovesBidiOverridesAndIsolates() {
        for (code in (0x202A..0x202E) + (0x2066..0x2069)) {
            val c = code.toChar()
            assertEquals("ab", sanitize("a${c}b"), "U+${code.toString(16)}")
            assertEquals("a${BIDI_MARK}b", sanitizeWith("a${c}b", true), "U+${code.toString(16)}")
        }
        assertEquals("gnp.exe", sanitize("\u202Egnp.exe"))
        // The neighbours of the two ranges are ordinary characters.
        assertEquals("\u2029\u202F\u2065\u206A", sanitize("\u2029\u202F\u2065\u206A"))
    }

    @Test
    fun sanitizeRemovesZeroWidthRunsAndMarksThemOnce() {
        for (code in listOf(0x200B, 0x200C, 0x200D, 0x2060, 0xFEFF)) {
            val c = code.toChar()
            assertEquals("ab", sanitize("a$c${c}b"), "U+${code.toString(16)}")
            assertEquals("a${ZW_MARK}b", sanitizeWith("a$c$c$c" + "b", true), "U+${code.toString(16)}")
        }
        assertEquals("", sanitize("\u200B\u200B\u200B\uFEFF\u2060"))
        assertEquals(ZW_MARK, sanitizeWith("\u200B\u200B\u200B\uFEFF\u2060", true))
        assertEquals("", sanitize("\u200D\u200D\u200D"))
    }

    @Test
    fun sanitizeKeepsALoneJoinerOnlyBetweenTwoVisibleCharacters() {
        val cases =
            listOf(
                "a\u200Db" to "a\u200Db",
                "a\u200Cb" to "a\u200Cb",
                "\u200Db" to "b",
                "a\u200D" to "a",
                "a \u200Db" to "a b",
                "a\u200D b" to "a b",
                "a\u200D\u200Db" to "ab",
                "a\u200D\u200Bb" to "ab",
                "a\u200Bb" to "ab",
                "a\u2060b" to "ab",
                // An ideographic space is white space for this rule.
                "a\u3000\u200Db" to "a\u3000b",
            )
        for ((input, want) in cases) {
            assertEquals(want, sanitize(input), input.map { it.code }.toString())
        }
    }

    @Test
    fun sanitizeLeavesOrdinaryTextVerbatim() {
        val text = "plain \u00E9 \u65E5\u672C\u8A9E \uD83D\uDC69 \u00A0 \u2028 line"
        assertEquals(text, sanitize(text))
        assertEquals("", sanitize(""))
    }

    @Test
    fun sanitizeStripsEveryHostileString() {
        val cases = hostileStrings()
        assertTrue(cases.size >= 50)
        for ((name, s) in cases) {
            // An unterminated OSC/CSI may eat the rest of its line, as a real terminal would; it must never reach
            // the next one.
            val clean = sanitize("$s\ntail")
            assertTrue(clean.none(::isUnsafe), "$name: $clean")
            assertTrue(clean.endsWith("\ntail"), "$name: $clean")
            assertTrue(!clean.contains('\u200B'), name)
        }
        assertTrue(sanitizeWith("${ESC_CHAR}[2J", true).contains(ESC_MARK.single()))
        assertEquals("\u2407", sanitizeWith("\u0007", true))
        assertEquals(BIDI_MARK, sanitizeWith("\u202E", true))
    }

    private fun isUnsafe(c: Char): Boolean {
        val control = (c.code < 0x20 || c.code in 0x7F..0x9F) && c != '\n' && c != '\t'
        val bidi = c.code in 0x202A..0x202E || c.code in 0x2066..0x2069
        return control || bidi
    }

    private fun hostileStrings(): List<Pair<String, String>> =
        listOf(
            "osc52 clipboard" to "$ESC_CHAR]52;c;aGVsbG8=$BEL_CHAR",
            "osc0 title" to "$ESC_CHAR]0;pwned$BEL_CHAR",
            "osc2 title st" to "$ESC_CHAR]2;pwned$ST_SEQ",
            "osc8 hyperlink" to "$ESC_CHAR]8;;http://evil${BEL_CHAR}click$ESC_CHAR]8;;$BEL_CHAR",
            "osc7 cwd" to "$ESC_CHAR]7;file://h/tmp$BEL_CHAR",
            "osc9 notify" to "$ESC_CHAR]9;hi$BEL_CHAR",
            "osc133 shell" to "$ESC_CHAR]133;A$BEL_CHAR",
            "osc1337 iterm" to "$ESC_CHAR]1337;File=:AAAA$BEL_CHAR",
            "osc10 colour" to "$ESC_CHAR]10;#000000$BEL_CHAR",
            "osc unterminated" to "$ESC_CHAR]0;never closed",
            "cursor up" to "$ESC_CHAR[5A",
            "cursor home" to "$ESC_CHAR[H",
            "cursor position" to "$ESC_CHAR[1;1H",
            "clear screen" to "$ESC_CHAR[2J",
            "clear scrollback" to "$ESC_CHAR[3J",
            "erase line" to "$ESC_CHAR[2K",
            "sgr red" to "$ESC_CHAR[31m",
            "sgr reset" to "$ESC_CHAR[0m",
            "sgr 256" to "$ESC_CHAR[38;5;196m",
            "sgr rgb" to "$ESC_CHAR[38;2;1;2;3m",
            "alt screen" to "$ESC_CHAR[?1049h",
            "hide cursor" to "$ESC_CHAR[?25l",
            "mouse on" to "$ESC_CHAR[?1000h",
            "scroll region" to "$ESC_CHAR[1;5r",
            "insert lines" to "$ESC_CHAR[10L",
            "csi unterminated" to "$ESC_CHAR[12;34",
            "csi private" to "$ESC_CHAR[>0c",
            "csi intermediate" to "$ESC_CHAR[ q",
            "ris" to "${ESC_CHAR}c",
            "save cursor" to "${ESC_CHAR}7",
            "restore cursor" to "${ESC_CHAR}8",
            "charset g0" to "$ESC_CHAR(0",
            "decaln" to "$ESC_CHAR#8",
            "dcs sixel" to "${ESC_CHAR}Pq#0;2;0;0;0#0~~$ST_SEQ",
            "dcs request" to "${ESC_CHAR}P\$qm$ST_SEQ",
            "apc" to "${ESC_CHAR}_Gf=24;AAAA$ST_SEQ",
            "pm" to "$ESC_CHAR^secret$ST_SEQ",
            "sos" to "${ESC_CHAR}Xsecret$ST_SEQ",
            "c1 csi" to "\u009B2J",
            "c1 osc" to "\u009D0;t\u0007",
            "bel" to "\u0007",
            "backspace overwrite" to "abc\b\b\bxyz",
            "carriage return overwrite" to "harmless\rEVIL",
            "vt ff nul" to "\u000B\u000C\u0000",
            "so si del" to "\u000E\u000F\u007F",
            "rtl override" to "\u202Egnp.exe",
            "isolates" to "\u2066\u2067\u2068\u2069",
            "embeddings" to "\u202A\u202B\u202C\u202D",
            "zero width run" to "\u200B\u200B\u200B\uFEFF\u2060",
            "zwj run" to "\u200D\u200D\u200D",
            "long word" to "x".repeat(400),
            "long words" to "word ".repeat(80),
            "wide" to "\u6F22".repeat(200),
            "combining flood" to "a" + "\u0301".repeat(300),
            "osc in fence" to "```sh\n$ESC_CHAR]52;c;AAAA${BEL_CHAR}echo\n```",
            "esc inside osc" to "$ESC_CHAR]0;$ESC_CHAR[2J$BEL_CHAR",
        )
}
