// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort.typing

/** One tap: where it landed in keyboard pixels, when, and the character it typed. */
data class Touch(val x: Float, val y: Float, val timeMs: Long, val typed: Char)

/** What the word being typed may be meant to be. */
data class Suggestions(
    /** Words to offer, best first. They have the capitals of what was typed. */
    val words: List<String> = emptyList(),
    /** The one of [words] that is certain enough to replace the typed word once it is finished. */
    val correction: String? = null,
)

/**
 * A finished word as it is [shown] in the text, and the taps or the glide that it came from. Without those, the user has
 * decided about it, and it only says something about the words around it.
 */
data class FinishedWord(val shown: String, val touches: List<Touch> = emptyList(), val path: List<PathPoint> = emptyList())

/** Puts [text] in place of what is from [start] to [end] in a longer text. */
data class TextChange(val start: Int, val end: Int, val text: String)

/** Turns taps into words. The Rust engine is behind this. */
interface SuggestionEngine {
    /** Whether what is typed with this says anything about how the user writes, and how well Flickwort works. */
    val teaches: Boolean get() = true

    /** Tells the engine where the letter keys are. Must be called again when the keyboard changes size. */
    fun setKeyboard(keys: List<Key>, keyWidth: Float, keyHeight: Float)

    /** Finds up to [limit] words for [touches]. [before] is the text before the word being typed. */
    fun suggest(touches: List<Touch>, before: String, limit: Int): Suggestions

    /**
     * Reads two words again to find out whether the space between them was a slip: inside a word as in "ti me", or a
     * letter too early or too late as in "th ecat".
     *
     * @param before the text before the first one
     * @return what both should be, which is one word or two, or null if they are fine
     */
    fun rejoin(first: List<Touch>, space: Touch, second: List<Touch>, before: String): String? = null

    /**
     * Judges the last words of a sentence again, after the last one of them has been finished.
     *
     * @param before the text before the first one
     * @param ends whether the sentence ends after the last word. Otherwise the last word always stays.
     * @return for each word what it should be, or null if it can stay as it is. That can be what was typed, to take back
     *   a correction.
     */
    fun revise(words: List<FinishedWord>, before: String, ends: Boolean): List<String?>

    /**
     * Reads the whole last sentence of [text], which ends with a finished word or a mark, and finds what is certainly wrong
     * in it, such as "an" before "house".
     *
     * @param ends whether the sentence ends there. Otherwise its last word always stays.
     * @return what to change, in order. The changes don't overlap.
     */
    fun mend(text: String, ends: Boolean): List<TextChange> = emptyList()

    /**
     * Finds up to [limit] words that gliding along [path] can mean, best first.
     *
     * @param before the text before the word
     */
    fun glide(path: List<PathPoint>, capitals: Capitals, before: String, limit: Int): List<String>

    /**
     * Finds the words of a sentence that was glided along [path] in one stroke. Nothing in the path tells where a word ends.
     *
     * @param capitals what the first word gets, or all of them if it is [Capitals.ALL]
     * @param before the text before the first word
     */
    fun glideSentence(path: List<PathPoint>, capitals: Capitals, before: String): StrokeSentence = StrokeSentence()

    /**
     * Finds up to [limit] words that may come next, best first, before anything is typed for them.
     *
     * @param before the text before the cursor
     */
    fun next(before: String, capitals: Capitals, limit: Int): List<String> = emptyList()

    /** Whether [word] is in the word list or one of the user's own. */
    fun knows(word: String): Boolean

    /**
     * Whether [word], which the engine does not know, is probably a mistake for a common word, or belongs to a language
     * that is not in use right now. Then it is not worth learning, however often it is typed.
     *
     * @param before the text before the word
     */
    fun isSlip(word: String, before: String): Boolean = false
}
