// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort.typing

/** A word that a stroke means, with the numbers of the first and the last point of the path that belong to it. */
data class StrokeWord(val text: String, val first: Int, val last: Int)

/** The [words] of a stroke. The first [settled] ones stay the same, however the stroke goes on. */
data class StrokeSentence(val words: List<StrokeWord> = emptyList(), val settled: Int = 0)

/**
 * What a stroke of several words means while the finger is still drawing it. Nothing of it is in the text field yet.
 *
 * It is read again and again as the path gets longer. What is settled is not read again, so a long stroke takes no longer
 * than a short one.
 *
 * @param before the text before the first word
 * @param commas returns the places of the spaces in a text that commas are missing before
 * @param mends whether to show the words as they are after [SuggestionEngine.mend]
 */
internal class Draft(
    private val before: String,
    private val capitals: Capitals,
    private val commas: (String) -> List<Int>,
    private val mends: Boolean,
) {
    /** A word with its part of the path, and what is behind it. */
    class Word(val text: String, val path: List<PathPoint>, val separator: String = " ")

    /**
     * What was found so far.
     *
     * @param settled how many of the [words] are certain
     * @param rest where the path begins that belongs to the others
     * @param changes what is wrong in the grammar of the [words]. They stay as they were glided until they are written.
     */
    class Reading(
        val words: List<Word> = emptyList(),
        val settled: Int = 0,
        val rest: Int = 0,
        private val changes: List<TextChange> = emptyList(),
    ) {
        /** All words with the [changes]. */
        val text: String
            get() {
                val text = StringBuilder(textOf(words))
                changes.reversed().forEach { text.replace(it.start, it.end, it.text) }
                return text.toString()
            }

        /** How much of the [text] is certain. */
        val settledLength: Int
            get() {
                val end = textOf(words.take(settled)).length
                return end + changes.filter { it.end <= end }.sumOf { it.text.length - (it.end - it.start) }
            }
    }

    /** Everything the finger has passed. It gets longer while the finger moves. */
    var path: List<PathPoint> = emptyList()

    /** How many points of the [path] were there when it was read last. */
    var pointsRead = 0

    /** Whether the engine is reading it right now. */
    var isBeingRead = false
    var reading = Reading()

    /** Whether there is enough new to read it again. */
    val hasMore get() = path.size - pointsRead >= FEWEST_NEW_POINTS

    /** Reads the [path] on from what was known in [last]. This takes a while, so it may run in another thread. */
    fun read(engine: SuggestionEngine, last: Reading, path: List<PathPoint>): Reading {
        val sure = last.words.take(last.settled)
        val rest = path.subList(last.rest, path.size)
        val start = before + sure.joined()
        val found = engine.glideSentence(rest, if (sure.isEmpty() || capitals == Capitals.ALL) capitals else Capitals.NONE, start)
        val words = sure + found.words.map { Word(it.text, rest.subList(it.first, it.last + 1)) }
        // only behind words that are certain, or the path would lose a bit of its start each time
        val next = if (found.settled == 0) 0 else found.words.getOrNull(found.settled)?.first ?: 0
        return withCommas(words).let { Reading(it, last.settled + found.settled, last.rest + next, changesIn(it, engine)) }
    }

    private fun changesIn(words: List<Word>, engine: SuggestionEngine): List<TextChange> {
        if (!mends || words.size < 2) return emptyList()
        // the words before are only changed when the new ones are written
        return engine.mend(before + textOf(words), ends = false).filter { it.start >= before.length }
            .map { TextChange(it.start - before.length, it.end - before.length, it.text) }
    }

    private fun withCommas(words: List<Word>): List<Word> {
        val text = StringBuilder(before)
        // where the space behind each word is
        val spaces = words.map { word ->
            text.append(word.text)
            text.length.also { text.append(' ') }
        }
        val missing = commas(text.toString().trimEnd()).toSet()
        return words.zip(spaces) { word, space -> Word(word.text, word.path, if (space in missing) ", " else " ") }
    }

    private companion object {
        /** Enough for the finger to have gone on a little. */
        const val FEWEST_NEW_POINTS = 6

        fun textOf(words: List<Word>) = words.joined().trimEnd()
    }
}

/** The words as they are written, with what is behind each one. */
internal fun List<Draft.Word>.joined() = joinToString("") { it.text + it.separator }
