package cox.syntax

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class TreeSitterHighlightsTest {
    private fun runs(
        grammar: Grammar,
        source: String,
    ) = assertNotNull(TreeSitterHighlights.highlight(grammar, source), "$grammar")

    @Test
    fun everyGrammarsQueriesCompileAndKeepTheText() {
        val samples =
            mapOf(
                Grammar.BASH to "echo \"hi\" | grep h # say\n",
                Grammar.GO to "package main\n\nfunc main() { println(1) }\n",
                Grammar.PYTHON to "def f(x):\n    return x + 1  # one\n",
                Grammar.RUST to "fn main() { let x = 1; }\n",
                Grammar.TSX to "const a = <div className=\"x\">{b}</div>;\n",
                Grammar.TYPESCRIPT to "interface A { b: number }\nconst c: A = { b: 1 };\n",
                Grammar.DOCKERFILE to "FROM alpine:3.20 AS base\nRUN apk add curl\n",
            )
        assertEquals(Grammar.entries.toSet(), samples.keys)
        for ((grammar, source) in samples) {
            val runs = runs(grammar, source)
            assertEquals(source, runs.joinToString("") { it.text }, "$grammar")
            assertTrue(runs.any { it.capture != null }, "$grammar: $runs")
        }
    }

    @Test
    fun anInnerNodeAndTheEarlierPatternDecideTheCapture() {
        val runs = runs(Grammar.RUST, "fn main() {}")
        assertEquals("keyword", runs.first { it.text == "fn" }.capture)
        assertEquals("function", runs.first { it.text == "main" }.capture)
    }

    /** The archive's bar for highlighting a language at all: more than two runs on a line of its code. */
    @Test
    fun tsxAndDockerfileSplitABodyLineIntoMoreThanTwoRuns() {
        val tsx = runs(Grammar.TSX, "  return <button>Click me</button>;")
        assertTrue(tsx.size > 2, "$tsx")
        val docker = runs(Grammar.DOCKERFILE, "FROM rust:latest")
        assertTrue(docker.size > 2, "$docker")
    }

    @Test
    fun anEmptySourceHasNoRuns() {
        assertEquals(emptyList(), runs(Grammar.PYTHON, ""))
    }
}
