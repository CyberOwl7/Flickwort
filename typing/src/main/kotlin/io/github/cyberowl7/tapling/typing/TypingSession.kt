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
 * @param wantsCapital whether the next word gets a capital after this text
 * @param letters the letter keys, or null as long as they are not on the screen
 */
class TypingSession(
    private val target: TextTarget,
    private var engine: SuggestionEngine?,
    private val suggests: Boolean,
    private val corrects: () -> Boolean = { false },
    private val learner: Learner? = null,
    private val isOtherLanguage: (String) -> Boolean = { false },
    private val makesPeriods: () -> Boolean = { true },
    private val wantsCapital: (String) -> Boolean = { false },
    private val letters: () -> KeyboardLayout? = { null },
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

    /** The word that was glided last, if nothing was typed since. The text field still shows it as being typed. */
    private var glided: Glided? = null

    /** The finished word that the cursor was put in, if nothing was typed since. */
    private var revisited: Revisited? = null

    /** How the latest words came to be, the last one first. Only kept until the user leaves the text field. */
    private val history = ArrayDeque<PastWord>()
    private var slide: Slide? = null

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

    /** The first of [words] is in the text, and the others may have been meant. */
    private class Glided(val words: List<String>, val before: String)

    /** [word] is around the cursor, with [left] of its characters before it. */
    private class Revisited(val word: String, val left: Int, val alternatives: List<String>)

    /**
     * A finished word as it is [shown], and what else may have been meant.
     *
     * @param original what it was before Tapling or the user changed it
     */
    private class PastWord(
        val shown: String,
        val original: String?,
        val touches: List<Touch> = emptyList(),
        val alternatives: List<String> = emptyList(),
    )

    /** The text around the cursor when a slide began, and where that was. */
    private class Slide(val position: Int, val before: String, val after: String)

    /** Right before the cursor, [written] was put in place of [original], in which [word] had been changed. */
    private class Undo(val written: String, val original: String, val word: String, val past: PastWord)

    /** Types the character of [touch], which already has the right case. */
    fun type(touch: Touch) = target.batch {
        val belongsToWord = touch.typed.isLetterOrDigit() || touch.typed == '\'' && word.isNotEmpty()
        val hadAddedSpace = addedSpace
        // a letter after a glided word starts the next one
        val needsSpace = glided != null && touch.typed.isLetterOrDigit()
        startKey()
        if (suggests && belongsToWord) {
            if (word.isEmpty()) before = target.textBefore(CONTEXT_LENGTH) + if (needsSpace) " " else ""
            if (needsSpace) target.commit(" ")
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

    /**
     * Types the word that was drawn by gliding along [path], with a space before it if it needs one.
     *
     * @return whether there is such a word
     */
    fun glide(path: List<PathPoint>, capitals: Capitals): Boolean {
        val engine = engine?.takeIf { suggests } ?: return false
        val text = if (word.isEmpty()) target.textBefore(CONTEXT_LENGTH) else before + (correction ?: typedWord())
        val needsSpace = word.isNotEmpty() || needsSpaceAfter(text)
        val context = if (needsSpace) "$text " else text
        // the text field could not know about the space
        val atLeast = if (needsSpace && capitals == Capitals.NONE && wantsCapital(context)) Capitals.FIRST else capitals
        val words = engine.glide(path, atLeast, context, SUGGESTIONS)
        if (words.isEmpty()) return false
        target.batch {
            startKey()
            if (word.isNotEmpty()) finishWord(" ") else if (needsSpace) target.commit(" ")
            undos.clear() // backspace is for the new word now
            previous = null
            target.compose(words.first())
            glided = Glided(words, context)
            remember(PastWord(words.first(), original = null, alternatives = words))
            refresh()
        }
        return true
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
        val hadGlided = glided != null
        startKey(keepsGlided = hadGlided)
        if (hadGlided) {
            glided = null
            history.removeFirstOrNull()
            target.commit("")
        } else if (undo != null && target.textBefore(undo.written.length) == undo.written) {
            target.deleteBefore(undo.written.length)
            target.commit(undo.original)
            remember(undo.past)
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

    /** Replaces the word being typed, or the one that the cursor was put in, with one of [suggestions]. */
    fun pick(suggestion: String) = target.batch {
        val glided = glided
        val revisited = revisited
        startKey(keepsGlided = true)
        this.glided = null
        val typed = typedWord()
        if (revisited != null) {
            target.deleteBefore(revisited.left)
            target.deleteAfter(revisited.word.length - revisited.left)
            target.commit(suggestion)
            remember(PastWord(suggestion, revisited.word, alternatives = revisited.alternatives))
            return@batch refresh()
        }
        val others = glided?.words.orEmpty()
        remember(PastWord(suggestion, glided?.words?.first() ?: typed, word.toList(), others))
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

    /** The user put the cursor somewhere. If that is in or at a finished word, offers what else it may be. */
    fun revisit() {
        if (!suggests || word.isNotEmpty() || glided != null || target.hasSelection()) return
        val text = target.textBefore(CONTEXT_LENGTH)
        val isPart = { char: Char -> char.isLetterOrDigit() || char == '\'' || char == '’' }
        val left = text.takeLastWhile(isPart).trimStart('\'', '’')
        val shown = left + target.textAfter(LONGEST_WORD).takeWhile(isPart).trimEnd('\'', '’')
        val before = text.dropLast(left.length)
        if (shown.none { it.isLetter() } || shown.any { it.isDigit() } || shown.length > LONGEST_WORD || isAttached(before)) return
        val past = history.find { it.shown == shown }
        val touches = past?.touches?.ifEmpty { null } ?: tapsFor(shown)
        val found = engine?.suggest(touches, before, SUGGESTIONS + 1)?.words.orEmpty()
        val alternatives = (listOfNotNull(past?.original) + past?.alternatives.orEmpty() + found).distinct() - shown
        revisited = Revisited(shown, left.length, alternatives.take(SUGGESTIONS))
        refresh()
    }

    /** The taps that type [text] exactly. */
    private fun tapsFor(text: String): List<Touch> {
        val keys = letters()?.keys.orEmpty()
        return text.map { char ->
            val key = keys.find { it.letter?.toCapital() == char.toCapital() }
            Touch(key?.centerX ?: Float.NaN, key?.centerY ?: Float.NaN, 0, char)
        }
    }

    /** A finger starts to slide to move the cursor or to delete words. Returns false if the app doesn't allow that. */
    fun startSlide(): Boolean {
        finish()
        val position = target.cursorPosition() ?: return false
        if (target.hasSelection()) target.select(position, position)
        slide = Slide(position, target.textBefore(SLIDE_LENGTH), target.textAfter(SLIDE_LENGTH))
        return true
    }

    /** Puts the cursor this many [characters] after where it was when the slide began, or before if negative. */
    fun slideCursor(characters: Int) {
        val slide = slide ?: return
        val change = if (characters < 0) -lengthOfLast(-characters, slide.before) else lengthOfFirst(characters, slide.after)
        target.select(slide.position + change, slide.position + change)
    }

    /** Selects this many [words] before where the cursor was when the slide began. */
    fun slideWords(words: Int) {
        val slide = slide ?: return
        target.select(slide.position - lengthOfLastWords(words, slide.before), slide.position)
    }

    /** The finger was lifted. Deletes the words that [slideWords] has selected, if there are any. */
    fun endSlide() {
        slide ?: return
        slide = null
        if (target.hasSelection()) target.commit("") else revisit()
        refresh()
    }

    /** Puts everything back to where it was when the slide began. */
    fun cancelSlide() {
        slide?.let { target.select(it.position, it.position) }
        slide = null
    }

    /**
     * Forgets what only the next key may depend on.
     *
     * @param keepsGlided whether the glided word can still be replaced. If not, it is finished.
     */
    private fun startKey(keepsGlided: Boolean = false) {
        if (glided != null && !keepsGlided) {
            target.finishComposing()
            glided = null
        }
        revisited = null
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
        remember(PastWord(shown, typed.takeIf { it != shown }, finished.touches))
        if (shown != typed) {
            target.commit(shown + separator)
            undos += Undo(shown + separator, typed + separator, plain, PastWord(typed, shown, finished.touches))
        } else {
            target.finishComposing()
            target.commit(separator)
            if (!isAttached(before) && engine?.knows(typed) == false && !isOtherLanguage(typed)) learner?.notice(plain)
        }
        if (earlier != null && better != null) {
            val rest = " $shown$separator"
            target.deleteBefore(earlier.shown.length + rest.length)
            target.commit(better + rest)
            remember(PastWord(better, earlier.typed.takeIf { it != better }, earlier.touches))
            val beforeEarlier = before.removeSuffix("${earlier.shown} ")
            // if this already brought back what was typed, there is nothing to undo
            if (better != earlier.typed) {
                val past = PastWord(earlier.typed, better, earlier.touches)
                undos += Undo(better + rest, earlier.typed + rest, plainForm(earlier.typed, beforeEarlier), past)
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

    private fun remember(past: PastWord) {
        if (past.shown == past.original) return remember(PastWord(past.shown, null, past.touches, past.alternatives))
        history.addFirst(past)
        if (history.size > MOST_HISTORY) history.removeLast()
    }

    private fun typedWord() = word.joinToString("") { it.typed.toString() }

    private fun refresh() {
        val engine = engine
        correction = null
        if (word.isEmpty() || engine == null) {
            suggestions = glided?.words ?: revisited?.alternatives ?: emptyList()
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
        private const val LONGEST_WORD = 40
        private const val MOST_HISTORY = 100

        /** How far one slide can go. */
        private const val SLIDE_LENGTH = 2000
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

        /** Whether a new word needs a space after [text]. */
        private fun needsSpaceAfter(text: String): Boolean {
            val last = text.lastOrNull() ?: return false
            return when {
                last == '"' -> text.count { it == '"' } % 2 == 0 // it closes a quote
                last.isLetterOrDigit() || last.isSurrogate() -> true
                else -> last in "$CLOSES_WORD”…%’"
            }
        }

        /** How long the first [characters] of [text] are together, in chars. An emoji can have many. */
        private fun lengthOfFirst(characters: Int, text: String): Int {
            if (characters == 0) return 0
            val boundaries = BreakIterator.getCharacterInstance()
            boundaries.setText(text)
            return boundaries.next(characters).let { if (it == BreakIterator.DONE) text.length else it }
        }

        private fun lengthOfLast(characters: Int, text: String): Int {
            if (characters == 0) return 0
            val boundaries = BreakIterator.getCharacterInstance()
            boundaries.setText(text)
            boundaries.last()
            return text.length - boundaries.next(-characters).let { if (it == BreakIterator.DONE) 0 else it }
        }

        /** How long the last [words] of [text] are together, with the spaces after them. A line break counts as one. */
        internal fun lengthOfLastWords(words: Int, text: String): Int {
            var start = text.length
            repeat(words) {
                while (start > 0 && text[start - 1].isWhitespace() && text[start - 1] != '\n') start--
                if (start > 0 && text[start - 1] == '\n') {
                    start--
                } else {
                    while (start > 0 && !text[start - 1].isWhitespace()) start--
                }
            }
            return text.length - start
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
