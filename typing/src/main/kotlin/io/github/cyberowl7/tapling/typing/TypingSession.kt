// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.tapling.typing

import java.text.BreakIterator

/**
 * Typing in one text field, from the moment it gets the keyboard until it loses it.
 *
 * @param suggests whether to collect letters into a word and suggest others for it. Must be false for passwords.
 */
class TypingSession(private val target: TextTarget, private var engine: SuggestionEngine?, private val suggests: Boolean) {
    private val word = ArrayList<Touch>()

    /** Whether the last thing typed was a space that Tapling added by itself, after a picked suggestion. */
    private var addedSpace = false
    private var lastSpaceMs = NEVER

    /** Up to [SUGGESTIONS] words for what is being typed, best first. */
    var suggestions: List<String> = emptyList()
        private set

    val isInWord get() = word.isNotEmpty()

    /** Types the character of [touch], which already has the right case. */
    fun type(touch: Touch) = target.batch {
        val belongsToWord = touch.typed.isLetterOrDigit() || touch.typed == '\'' && word.isNotEmpty()
        if (suggests && belongsToWord) {
            // a selection is replaced by the composing text
            word += touch
            target.compose(typedWord())
        } else {
            endWord()
            if (addedSpace && touch.typed in CLOSES_WORD && target.textBefore(1) == " ") {
                target.deleteBefore(1)
                target.commit("${touch.typed} ")
                lastSpaceMs = NEVER
                refresh()
                return@batch // the space is still one that Tapling added
            }
            target.commit(touch.typed.toString())
        }
        addedSpace = false
        lastSpaceMs = NEVER
        refresh()
    }

    /** Types a space, or turns the last one into a period if there were two quickly after each other. */
    fun space(timeMs: Long) = target.batch {
        endWord()
        val before = target.textBefore(2)
        val isDouble = lastSpaceMs != NEVER && timeMs - lastSpaceMs <= DOUBLE_SPACE_MS
        if (suggests && isDouble && before.length == 2 && before[1] == ' ' && before[0].isLetterOrDigit()) {
            target.deleteBefore(1)
            target.commit(". ")
            lastSpaceMs = NEVER
        } else {
            target.commit(" ")
            lastSpaceMs = timeMs
        }
        addedSpace = false
        refresh()
    }

    fun newLine() = target.batch {
        endWord()
        target.commit("\n")
        addedSpace = false
        lastSpaceMs = NEVER
        refresh()
    }

    fun backspace() = target.batch {
        addedSpace = false
        lastSpaceMs = NEVER
        if (word.isNotEmpty()) {
            word.removeAt(word.lastIndex)
            target.compose(typedWord())
        } else if (target.hasSelection()) {
            target.commit("")
        } else {
            val length = lastCharacterLength(target.textBefore(LONGEST_CHARACTER))
            if (length > 0) target.deleteBefore(length) else target.pressBackspace()
        }
        refresh()
    }

    /** Replaces the word being typed with one of [suggestions]. */
    fun pick(suggestion: String) = target.batch {
        word.clear()
        target.commit("$suggestion ")
        addedSpace = true
        lastSpaceMs = NEVER
        refresh()
    }

    /** Keeps the word being typed as it is and starts over, for example because the cursor was moved. */
    fun finish() {
        endWord()
        addedSpace = false
        lastSpaceMs = NEVER
        refresh()
    }

    /**
     * Goes on with the [engine] of another language, even in the middle of a word.
     *
     * @param letters its letter keys, which may be in other places than the ones that were tapped so far
     */
    fun switchTo(engine: SuggestionEngine?, letters: KeyboardLayout?) {
        this.engine = engine
        word.replaceAll { touch ->
            val key = letters?.keys?.find { it.letter?.toCapital() == touch.typed.toCapital() }
            if (key == null) touch else touch.copy(x = key.centerX, y = key.centerY)
        }
        refresh()
    }

    private fun endWord() {
        if (word.isEmpty()) return
        word.clear()
        target.finishComposing()
    }

    private fun typedWord() = word.joinToString("") { it.typed.toString() }

    private fun refresh() {
        val engine = engine
        if (word.isEmpty() || engine == null) {
            suggestions = emptyList()
            return
        }
        val typed = typedWord()
        // the target counts the composing text as text before the cursor
        val before = target.textBefore(CONTEXT_LENGTH + typed.length).removeSuffix(typed)
        // one more than needed, because what is already typed is no help
        suggestions = engine.suggest(word, before, SUGGESTIONS + 1)
            .map { matchCase(it, typed) }
            .distinct()
            .filter { it != typed }
            .take(SUGGESTIONS)
    }

    companion object {
        const val SUGGESTIONS = 3
        private const val NEVER = Long.MIN_VALUE
        private const val DOUBLE_SPACE_MS = 700
        private const val CONTEXT_LENGTH = 200
        private const val LONGEST_CHARACTER = 64
        private const val CLOSES_WORD = ".,!?;:)"

        /** Gives [suggestion] the capitals of [typed]. */
        internal fun matchCase(suggestion: String, typed: String): String {
            val letters = typed.filter { it.isLetter() }
            return when {
                letters.length > 1 && letters.all { it.isUpperCase() } -> suggestion.map { it.toCapital() }.joinToString("")
                letters.firstOrNull()?.isUpperCase() == true -> suggestion.replaceFirstChar { it.uppercase() }
                else -> suggestion
            }
        }

        /** How many chars the last visible character of [text] has. An emoji can have many. */
        internal fun lastCharacterLength(text: String): Int {
            if (text.isEmpty()) return 0
            val characters = BreakIterator.getCharacterInstance()
            characters.setText(text)
            return characters.last() - characters.previous()
        }
    }
}
