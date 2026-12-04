package cox.render

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class StyledDocTest {
    private val fixture =
        "# Title\n\nSome `code` and **bold [docs](https://x.dev/a)** at <https://x.dev/b>.\n\n## Steps\n\n" +
            "- one\n- two with `ls`\n  - nested\n\n1. first\n2. second\n\n```rust\nfn main() {}\n```\n\n" +
            "> quoted\n\n---\n\n| a | b |\n|---|---|\n| 1 | 2 |\n"

    private fun parse(markdown: String) = parseMarkdown(markdown, Glyphs.UNICODE, SCRIPTED, SyntaxTheme.DARK)

    private fun line(
        marker: String = "",
        depth: Int = 0,
        vararg spans: StyledSpan,
    ) = TextLine(marker = marker, depth = depth, spans = spans.toList())

    private val fixtureParagraph =
        StyledSpan("", bold = true).let { bold ->
            val url = "https://x.dev/a"
            listOf(
                StyledSpan("Some "),
                StyledSpan("code", StyleToken.ACCENT),
                StyledSpan(" and "),
                bold.copy(text = "bold "),
                bold.copy(text = "docs", underline = true),
                bold.copy(text = " ("),
                bold.copy(text = url, link = url),
                bold.copy(text = ")"),
                StyledSpan(" at "),
                StyledSpan("https://x.dev/b", underline = true, link = "https://x.dev/b"),
                StyledSpan("."),
            )
        }

    @Test
    fun markdownParsesIntoTaggedBlocksWithoutATerminal() {
        val fg = SyntaxTheme.DARK.color(null)
        val expected =
            listOf(
                Block.Text(TextKind.Heading(1), listOf(line(spans = arrayOf(StyledSpan("Title", bold = true))))),
                Block.Text(TextKind.Paragraph, listOf(TextLine(spans = fixtureParagraph))),
                Block.Text(TextKind.Heading(2), listOf(line(spans = arrayOf(StyledSpan("Steps", bold = true))))),
                Block.Text(
                    TextKind.List,
                    listOf(
                        line("•", 0, StyledSpan("one")),
                        line("•", 0, StyledSpan("two with "), StyledSpan("ls", StyleToken.ACCENT)),
                        line("•", 1, StyledSpan("nested")),
                    ),
                ),
                Block.Text(
                    TextKind.List,
                    listOf(line("1.", 0, StyledSpan("first")), line("2.", 0, StyledSpan("second"))),
                ),
                Block.Code(
                    "rust",
                    listOf(
                        listOf(
                            StyledSpan("fn", rgb = Color.Rgb(180, 142, 173)),
                            StyledSpan(" ", rgb = fg),
                            StyledSpan("main", rgb = Color.Rgb(143, 161, 179)),
                            StyledSpan("(", rgb = fg),
                            StyledSpan(")", rgb = fg),
                            StyledSpan(" ", rgb = fg),
                            StyledSpan("{", rgb = fg),
                            StyledSpan("}", rgb = fg),
                        ),
                    ),
                ),
                Block.Text(TextKind.Quote, listOf(TextLine(quote = 1, spans = listOf(StyledSpan("quoted"))))),
                Block.Rule,
                Block.Table(listOf(listOf("a", "b"), listOf("1", "2"))),
            )
        assertEquals(expected, parse(fixture).blocks)
    }

    @Test
    fun onlyARunThatShowsItsUrlCarriesTheLink() {
        val links =
            parse("[docs](https://x.dev/a)")
                .blocks
                .filterIsInstance<Block.Text>()
                .flatMap { b -> b.lines.flatMap { it.spans } }
                .mapNotNull { s -> s.link?.let { s.text to it } }
        assertEquals(listOf("https://x.dev/a" to "https://x.dev/a"), links)
    }

    private fun lines(markdown: String) =
        parse(markdown).blocks.filterIsInstance<Block.Text>().flatMap { b ->
            b.lines.map { l -> listOf(b.kind, l.quote, l.depth, l.marker, l.spans.joinToString("") { it.text }) }
        }

    @Test
    fun headingsQuotesAndItemsCarryLevelAndMarkerApartFromTheirText() {
        assertEquals(
            listOf(
                listOf(TextKind.Heading(2), 0, 0, "", "Plan"),
                listOf(TextKind.Quote, 1, 0, "", "outer"),
                listOf(TextKind.Quote, 2, 0, "", "inner"),
                listOf(TextKind.List, 0, 0, "•", "one"),
                listOf(TextKind.List, 0, 1, "•", "two"),
                listOf(TextKind.List, 0, 0, "3.", "three"),
            ),
            lines("## Plan\n\n> outer\n>\n> > inner\n\n- one\n  - two\n\n3. three"),
        )
    }

    @Test
    fun aListInAQuoteKeepsItsBarsAndTheQuoteResumesAfterIt() {
        assertEquals(
            listOf(listOf(TextKind.List, 1, 0, "•", "item"), listOf(TextKind.Quote, 1, 0, "", "after")),
            lines("> - item\n>\n> after"),
        )
    }

    private fun code(body: String) = Block.Code("rs", body.lines().map { listOf(StyledSpan(it)) })

    @Test
    fun aFenceOutgrowsTheLongestBacktickRun() {
        assertEquals("`````rs\na ``` b\n````\n`````", markdownOf(code("a ``` b\n````")))
        assertEquals("```rs\nplain\n```", markdownOf(code("plain")))
    }

    @Test
    fun aNestedListKeepsItsDepth() {
        assertEquals("- one\n  - two\n\n3. three", parse("- one\n  - two\n\n3. three").markdown())
    }

    @Test
    fun headingsQuotesTablesAndMarksWriteTheirMarkdown() {
        val doc = parse("## Plan\n\n> quoted **b** *i*\n\n| a | b |\n|---|---|\n| 1 | 2 |\n\n---")
        assertEquals("## Plan\n\n> quoted **b** _i_\n\n| a | b |\n| --- | --- |\n| 1 | 2 |\n\n---", doc.markdown())
        assertNull(markdownOf(Block.Table(emptyList())))
    }

    @Test
    fun inlineMarksBreaksEntitiesAndTasksBecomeRuns() {
        val doc = parse("a\nb  \nc\\\nd &amp; \\* *e* ~~s~~ www.x.dev\n\n- [ ] task\n- [x] done")
        val para = (doc.blocks[0] as Block.Text).lines.map { l -> l.spans.joinToString("") { it.text } }
        assertEquals(listOf("a b", "c", "d & * e s www.x.dev"), para)
        val spans = (doc.blocks[0] as Block.Text).lines[2].spans
        assertEquals("e", spans.single { it.italic }.text)
        assertEquals("s", spans.single { it.strike }.text)
        val tasks = (doc.blocks[1] as Block.Text).lines.map { l -> l.spans.joinToString("") { it.text } }
        assertEquals(listOf("[ ] task", "[x] done"), tasks)
    }

    @Test
    fun numericReferencesResolveAndAnInvalidOneIsTheReplacementCharacter() {
        val text = (parse("&#35; &#x1F600; &#0; &nosuch;").blocks.single() as Block.Text).lines.single().spans
        assertEquals("# \uD83D\uDE00 \uFFFD &nosuch;", text.joinToString("") { it.text })
    }
}
