// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort.typing

import io.github.cyberowl7.flickwort.typing.TypingReport.Change
import io.github.cyberowl7.flickwort.typing.TypingReport.Kind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TypingReportTest {
    private val report = TypingReport(today = 20_000)

    @Test fun `everything is there again after it was stored`() {
        repeat(3) { report.onWord(isGlided = it == 0) }
        report.onCorrection()
        report.onUndone("teh", "the")
        report.onFixed("ti me", "time", isGlided = false)
        report.onFixed("of", "if", isGlided = true)
        val again = TypingReport(report.toString(), today = 20_009)
        assertEquals(report.toString(), again.toString())
        assertEquals(20_000, again.since)
        assertEquals(listOf(3, 1, 1), listOf(again.words, again.glides, again.corrections))
        assertEquals(listOf(Change("the", "teh", 1)), again.changes(Kind.UNDONE))
        assertEquals(listOf(Change("ti me", "time", 1)), again.changes(Kind.FIXED))
        assertEquals(1, again.total(Kind.GLIDED))
    }

    @Test fun `the most frequent changes come first, then the latest`() {
        for (word in listOf("a", "b", "c", "A", "d")) report.onFixed(word, "x", isGlided = false)
        assertEquals(listOf("A" to 2, "d" to 1, "c" to 1, "b" to 1), report.changes(Kind.FIXED).map { it.wrong to it.times })
    }

    @Test fun `capitals count if nothing else was changed`() {
        report.onUndone("haus", "Haus")
        report.onUndone("Haus", "haus")
        assertEquals(2, report.changes(Kind.UNDONE).size)
    }

    @Test fun `what may be a secret is counted, but not kept`() {
        for (text in listOf("hunter2", "me@example", "a b c", "x\ty", "x\ny", "", "x".repeat(41))) report.onFixed(text, "word", isGlided = false)
        assertEquals(emptyList(), report.changes(Kind.FIXED))
        assertEquals(7, report.total(Kind.FIXED))
    }

    @Test fun `there is a limit`() {
        val words = ('a'..'z').flatMap { first -> ('a'..'z').map { "$first$it" } }
        repeat(2) { report.onFixed("often", "x", isGlided = false) }
        for (word in words) report.onFixed(word, "x", isGlided = false)
        val kept = report.changes(Kind.FIXED).map { it.wrong }
        assertEquals(listOf("often") + words.takeLast(99).reversed(), kept)
    }

    @Test fun `words can be forgotten`() {
        report.onFixed("Zoe", "Zoë", isGlided = false)
        report.onUndone("ti me", "time")
        report.onFixed("of", "if", isGlided = true)
        assertFalse(report.forget(listOf("other")))
        assertTrue(report.forget(listOf("zoë", "me")))
        report.remove(Kind.GLIDED, Change("of", "if", 1))
        assertEquals(emptyList(), Kind.entries.flatMap(report::changes))
        assertFalse(report.toString().contains("Zo"))
    }

    @Test fun `a broken file does no harm`() {
        val report = TypingReport("words\t-3\nFIXED\ta\tb\nFIXED\t\nnonsense\nglides\t4\n\t\t\t\n", today = 5)
        assertEquals(listOf(0, 4), listOf(report.words, report.glides))
        assertEquals(5, report.since)
    }
}
