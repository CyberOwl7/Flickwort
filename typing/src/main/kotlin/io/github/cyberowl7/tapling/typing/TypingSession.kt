// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.tapling.typing

import java.text.BreakIterator

/** Remembers what the user makes of the words that Tapling does not know. */
interface Learner {
    /** The user made clear that they mean [word]. */
    fun learn(word: String)

    /** The user typed [word], which is in no word list, and left it that way. */
    fun notice(word: String)
}

/**
 * Typing in one text field, from the moment it gets the keyboard until it loses it.
 *
 * @param suggests whether to collect letters into a word and suggest others for it. Must be false for passwords.
 * @param corrects whether to replace a finished word if the engine is certain that another one was meant
 * @param learner null if nothing may be remembered about what is typed here
 * @param isOtherLanguage whether a word belongs to another language the user types in, so that at most its capitals
 *   are corrected
 * @param makesPeriods whether two quick spaces after a word make a period
 */
class TypingSession(
    private val target: TextTarget,
    private var engine: SuggestionEngine?,
    private val suggests: Boolean,
    private val corrects: () -> Boolean = { false },
    private val learner: Learner? = null,
    private val isOtherLanguage: (String) -> Boolean = { false },
    private val makesPeriods: () -> Boolean = { true },
) {
    private val word = ArrayList<Touch>()

    /** The text before the word being typed. Read before the word is written, see [TextTarget.textBefore]. */
    private var before = ""

    /** The word before the one being typed, if only a space is between them and Tapling may still change it. */
    private var previous: FinishedWord? = null

    /** How to take back the changes that were made with the last key, the last one first. */
    private val undos = ArrayDeque<Undo>()

    /** Whether the last thing typed was a space that Tapling added by itself, after a picked suggestion. */
    private var addedSpace = false
    private var lastSpaceMs = NEVER

    /**
     * Up to [SUGGESTIONS] words for what is being typed, best first. If the first one is the [correction], the second
     * one is what was typed, so that it can be kept.
     */
    var suggestions: List<String> = emptyList()
        private set

    /** What the word being typed will be changed into when it is finished. */
    var correction: String? = null
        private set

    val isInWord get() = word.isNotEmpty()

    /** A word that was [typed], and [shown] that way or corrected. */
    private class FinishedWord(val touches: List<Touch>, val typed: String, val shown: String)

    /** Right before the cursor, [written] was put in place of [original], in which [word] had been changed. */
    private class Undo(val written: String, val original: String, val word: String)

    /** Types the character of [touch], which already has the right case. */
    fun type(touch: Touch) = target.batch {
        val belongsToWord = touch.typed.isLetterOrDigit() || touch.typed == '\'' && word.isNotEmpty()
        val hadAddedSpace = addedSpace
        startKey()
        if (suggests && belongsToWord) {
            if (word.isEmpty()) before = target.textBefore(CONTEXT_LENGTH)
            // a selection is replaced by the composing text
            word += touch
            target.compose(typedWord())
        } else if (word.isNotEmpty() && touch.typed in FINISHES_WORD) {
            finishWord(touch.typed.toString())
        } else {
            endWord()
            if (hadAddedSpace && touch.typed in CLOSES_WORD && target.textBefore(1) == " ") {
                target.deleteBefore(1)
                target.commit("${touch.typed} ")
                addedSpace = true // still the same one
            } else {
                target.commit(touch.typed.toString())
            }
        }
        refresh()
    }

    /** Types a space, or turns the last one into a period if there were two quickly after each other. */
    fun space(timeMs: Long) = target.batch {
        val lastMs = lastSpaceMs
        startKey()
        if (word.isNotEmpty()) {
            finishWord(" ")
            lastSpaceMs = timeMs
        } else {
            val before = target.textBefore(2)
            val isDouble = lastMs != NEVER && timeMs - lastMs <= DOUBLE_SPACE_MS
            if (suggests && isDouble && makesPeriods() && before.length == 2 && before[1] == ' ' && before[0].isLetterOrDigit()) {
                target.deleteBefore(1)
                target.commit(". ")
            } else {
                target.commit(" ")
                lastSpaceMs = timeMs
            }
        }
        refresh()
    }

    fun newLine() = target.batch {
        startKey()
        if (word.isNotEmpty()) finishWord("\n") else target.commit("\n")
        refresh()
    }

    /** Deletes the last character, or takes back the change that was made with the last key. */
    fun backspace() = target.batch {
        val undo = undos.removeLastOrNull()
        val others = undos.toList()
        startKey()
        if (undo != null && target.textBefore(undo.written.length) == undo.written) {
            target.deleteBefore(undo.written.length)
            target.commit(undo.original)
            learner?.learn(undo.word)
            undos += others
        } else if (word.isNotEmpty()) {
            word.removeAt(word.lastIndex)
            target.compose(typedWord())
        } else if (target.hasSelection()) {
            target.commit("")
        } else {
            val length = lastCharacterLength(target.textBefore(LONGEST_CHARACTER))
            if (length > 0) target.deleteBefore(length) else target.pressBackspace()
        }
        if (word.isEmpty()) previous = null
        refresh()
    }

    /** Replaces the word being typed with one of [suggestions]. */
    fun pick(suggestion: String) = target.batch {
        startKey()
        val typed = typedWord()
        if (correction != null && suggestion == typed) learner?.learn(plainForm(typed, before))
        word.clear()
        previous = null // the user has decided
        target.commit("$suggestion ")
        addedSpace = true
        refresh()
    }

    /** Keeps the word being typed as it is and starts over, for example because the cursor was moved. */
    fun finish() {
        startKey()
        endWord()
        refresh()
    }

    /**
     * Goes on with the [engine] of another language, even in the middle of a word.
     *
     * @param letters its letter keys, which may be in other places than the ones that were tapped so far
     */
    fun switchTo(engine: SuggestionEngine?, letters: KeyboardLayout?) {
        this.engine = engine
        previous = null // its taps were on the old keys
        word.replaceAll { touch ->
            val key = letters?.keys?.find { it.letter?.toCapital() == touch.typed.toCapital() }
            if (key == null) touch else touch.copy(x = key.centerX, y = key.centerY)
        }
        refresh()
    }

    /** Forgets what only the next key may depend on. */
    private fun startKey() {
        addedSpace = false
        lastSpaceMs = NEVER
        undos.clear()
    }

    /** Ends the word being typed, if there is one, without changing it. */
    private fun endWord() {
        previous = null
        if (word.isEmpty()) return
        word.clear()
        target.finishComposing()
    }

    /** Ends the word being typed with [separator], and corrects it and the one before if that is called for. */
    private fun finishWord(separator: String) {
        val typed = typedWord()
        val shown = correction ?: typed
        val plain = plainForm(typed, before)
        val finished = FinishedWord(word.toList(), typed, shown)
        val earlier = previous
        val better = earlier?.let { reconsider(it, shown) }
        word.clear()
        if (shown != typed) {
            target.commit(shown + separator)
            undos += Undo(shown + separator, typed + separator, plain)
        } else {
            target.finishComposing()
            target.commit(separator)
            if (!isAttached(before) && engine?.knows(typed) == false && !isOtherLanguage(typed)) learner?.notice(plain)
        }
        if (earlier != null && better != null) {
            val rest = " $shown$separator"
            target.deleteBefore(earlier.shown.length + rest.length)
            target.commit(better + rest)
            val beforeEarlier = before.removeSuffix("${earlier.shown} ")
            // if this already brought back what was typed, there is nothing to undo
            if (better != earlier.typed) {
                undos += Undo(better + rest, earlier.typed + rest, plainForm(earlier.typed, beforeEarlier))
            }
        }
        previous = finished.takeIf { corrects() && separator == " " }
    }

    /** Returns what [earlier], the end of [before], should be now that [after] follows it, or null if it can stay. */
    private fun reconsider(earlier: FinishedWord, after: String): String? {
        val old = "${earlier.shown} "
        if (!before.endsWith(old)) return null
        val beforeOld = before.removeSuffix(old)
        if (isAttached(beforeOld)) return null
        return engine?.reconsider(earlier.touches, beforeOld, after)?.takeIf { it != earlier.shown && isAllowed(earlier.typed, it) }
    }

    private fun isAllowed(typed: String, correction: String) = typed.equals(correction, ignoreCase = true) || !isOtherLanguage(typed)

    private fun typedWord() = word.joinToString("") { it.typed.toString() }

    private fun refresh() {
        val engine = engine
        correction = null
        if (word.isEmpty() || engine == null) {
            suggestions = emptyList()
            return
        }
        val typed = typedWord()
        val found = engine.suggest(word, before, SUGGESTIONS)
        if (corrects() && !isAttached(before)) correction = found.correction?.takeIf { isAllowed(typed, it) }
        suggestions = (listOfNotNull(correction, typed.takeIf { correction != null }) + found.words)
            .distinct()
            .take(SUGGESTIONS)
    }

    companion object {
        const val SUGGESTIONS = 3
        private const val NEVER = Long.MIN_VALUE
        private const val DOUBLE_SPACE_MS = 700
        private const val CONTEXT_LENGTH = 200
        private const val LONGEST_CHARACTER = 64
        private const val CLOSES_WORD = ".,!?;:)"
        private const val FINISHES_WORD = "$CLOSES_WORD\"”"
        private const val BEFORE_WORD = "\"“”„'‘([{¿¡*~…!?,;:—–"

        private const val ENDS_SENTENCE = ".!?…:\n"

        /** Whether a word after [before] is part of something longer, like a web address or a hashtag. */
        private fun isAttached(before: String) =
            before.isNotEmpty() && !before.last().isWhitespace() && before.last() !in BEFORE_WORD

        /** Returns how [typed] is to be remembered: without capitals that say nothing about the word itself. */
        private fun plainForm(typed: String, before: String): String {
            val sentence = before.trimEnd(' ', '"', '“', '„', '(', '\'')
            return when {
                typed.length > 1 && typed.none { it.isLowerCase() } -> typed.lowercase()
                sentence.isEmpty() || sentence.last() in ENDS_SENTENCE -> typed.replaceFirstChar { it.lowercase() }
                else -> typed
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
