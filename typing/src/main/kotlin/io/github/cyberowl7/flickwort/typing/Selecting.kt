// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort.typing

import java.text.BreakIterator

/** A part of a text, from [start] up to [end]. */
data class Span(val start: Int, val end: Int) {
    val isEmpty get() = start == end

    operator fun contains(other: Span) = start <= other.start && other.end <= end
}

/** A way to move the cursor. */
enum class Move(val isBack: Boolean) {
    PREVIOUS_CHARACTER(true), NEXT_CHARACTER(false),
    PREVIOUS_WORD(true), NEXT_WORD(false),
    LINE_UP(true), LINE_DOWN(false),
    START(true), END(false),
}

/** Finds words, sentences and paragraphs, to select them or to move the cursor past them. */
object Selecting {
    /**
     * Returns the smallest part of [text] that is more than what is [selected]: the word, the sentence, the paragraph or
     * everything. Null if there is no more. If nothing is selected, that is where the cursor is.
     */
    fun widen(text: String, selected: Span): Span? =
        sequenceOf(::wordAt, ::sentenceAt, { all, place -> trim(all, linesAt(all, place)) }, { all, _ -> Span(0, all.length) })
            .map { find -> find(text, selected) }
            .firstOrNull { it != null && !it.isEmpty && (selected.isEmpty || selected in it && it != selected) }

    /** Where the word after [position] ends, or the text if there is none. */
    fun wordAfter(text: String, position: Int) = words(text).firstOrNull { it.end > position }?.end ?: text.length

    /** Where the word before [position] begins, or the text if there is none. */
    fun wordBefore(text: String, position: Int) = words(text).lastOrNull { it.start < position }?.start ?: 0

    /** The word that [place] is in or at. Between words, the one before, because that was typed last. */
    private fun wordAt(text: String, place: Span): Span? {
        val words = words(text)
        if (!place.isEmpty) return words.find { place in it }
        return words.find { it.start <= place.start && place.start < it.end } ?: words.findLast { it.end <= place.start } ?: words.firstOrNull()
    }

    private fun sentenceAt(text: String, place: Span): Span? {
        val paragraph = linesAt(text, place)
        val inside = text.substring(paragraph.start, paragraph.end)
        return parts(BreakIterator.getSentenceInstance(), inside)
            .map { trim(inside, it) }
            .map { Span(it.start + paragraph.start, it.end + paragraph.start) }
            .find { place in it }
    }

    /** The lines that [place] is in, without the line breaks around them. */
    private fun linesAt(text: String, place: Span): Span {
        val start = if (place.start == 0) 0 else text.lastIndexOf('\n', place.start - 1) + 1
        val end = text.indexOf('\n', place.end).let { if (it < 0) text.length else it }
        return Span(start, end)
    }

    private fun words(text: String) =
        parts(BreakIterator.getWordInstance(), text).filter { part -> (part.start until part.end).any { text[it].isLetterOrDigit() } }

    private fun parts(breaks: BreakIterator, text: String): List<Span> {
        breaks.setText(text)
        return generateSequence(breaks.first()) { breaks.next().takeIf { it != BreakIterator.DONE } }.zipWithNext(::Span).toList()
    }

    private fun trim(text: String, part: Span): Span {
        var (start, end) = part
        while (start < end && text[start].isWhitespace()) start++
        while (end > start && text[end - 1].isWhitespace()) end--
        return Span(start, end)
    }
}
