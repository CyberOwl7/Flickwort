// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.tapling.typing

/** One tap: where it landed in keyboard pixels, when, and the character it typed. */
data class Touch(val x: Float, val y: Float, val timeMs: Long, val typed: Char)

/** Turns taps into words. The Rust engine is behind this. */
interface SuggestionEngine {
    /** Tells the engine where the letter keys are. Must be called again when the keyboard changes size. */
    fun setKeyboard(keys: List<Key>, keyWidth: Float, keyHeight: Float)

    /** Returns up to [limit] words for [touches], best first. [before] is the text before the word being typed. */
    fun suggest(touches: List<Touch>, before: String, limit: Int): List<String>
}
