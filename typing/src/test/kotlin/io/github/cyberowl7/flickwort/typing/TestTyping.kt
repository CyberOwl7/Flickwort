// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort.typing

/** Taps keys once per second. */
internal class Typist {
    var now = 0L
        private set

    /** Types [text], in which "<" is backspace. */
    fun type(session: TypingSession, text: String) = text.forEach {
        now += 1000
        when (it) {
            ' ' -> session.space(now)
            '\n' -> session.newLine()
            '<' -> session.backspace()
            else -> session.type(Touch(0f, 0f, now, it))
        }
    }
}

/** What the keys of these taps say. */
internal fun List<Touch>.text() = joinToString("") { it.typed.toString() }

/** An engine that knows every word and never has anything to say. */
internal abstract class FakeSuggestions : SuggestionEngine {
    override fun setKeyboard(keys: List<Key>, keyWidth: Float, keyHeight: Float) = Unit
    override fun suggest(touches: List<Touch>, before: String, limit: Int) = Suggestions()
    override fun revise(words: List<FinishedWord>, before: String, ends: Boolean): List<String?> = words.map { null }
    override fun glide(path: List<PathPoint>, capitals: Capitals, before: String, limit: Int) = emptyList<String>()
    override fun knows(word: String) = true
}
