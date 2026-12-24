// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.tapling.typing

/** One tap: where it landed in keyboard pixels, when, and the character it typed. */
data class Touch(val x: Float, val y: Float, val timeMs: Long, val typed: Char)

/** What the word being typed may be meant to be. */
data class Suggestions(
    /** Words to offer, best first. They have the capitals of what was typed. */
    val words: List<String> = emptyList(),
    /** The one of [words] that is certain enough to replace the typed word once it is finished. */
    val correction: String? = null,
)

/** Turns taps into words. The Rust engine is behind this. */
interface SuggestionEngine {
    /** Tells the engine where the letter keys are. Must be called again when the keyboard changes size. */
    fun setKeyboard(keys: List<Key>, keyWidth: Float, keyHeight: Float)

    /** Finds up to [limit] words for [touches]. [before] is the text before the word being typed. */
    fun suggest(touches: List<Touch>, before: String, limit: Int): Suggestions

    /**
     * Judges a finished word again, now that [after] follows it.
     *
     * @return what the word should be, which can be what was typed, or null if that is not certain
     */
    fun reconsider(touches: List<Touch>, before: String, after: String): String?

    /**
     * Finds up to [limit] words that gliding along [path] can mean, best first.
     *
     * @param before the text before the word
     */
    fun glide(path: List<PathPoint>, capitals: Capitals, before: String, limit: Int): List<String>

    /** Whether [word] is in the word list or one of the user's own. */
    fun knows(word: String): Boolean
}
