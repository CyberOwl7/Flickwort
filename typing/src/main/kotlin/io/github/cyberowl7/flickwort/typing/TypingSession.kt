// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort.typing

import io.github.cyberowl7.flickwort.typing.UndoLog.Kind
import java.text.BreakIterator

/** Remembers what the user makes of the words that Flickwort does not know. */
interface Learner {
    /** The user made clear that they mean [word]. */
    fun learn(word: String)

    /** The user typed [word], which is in no word list, and left it that way. */
    fun notice(word: String)

    /** What was passed to [notice] turned out to be only a part of a word. */
    fun unnotice(word: String) = Unit

    /** The user is done with [text], in which they typed [words] themselves. */
    fun study(text: String, words: List<String>) = Unit
}

/** Which spaces Flickwort adds by itself. */
enum class Spacing {
    /** Between words and after punctuation. */
    SENTENCES,

    /** Only between words, because a period can be in the middle of something, like in a web address. */
    WORDS,

    /** None, like in an email address. */
    NONE,
}

/**
 * Typing in one text field, from the moment it gets the keyboard until it loses it.
 *
 * @param suggests whether to collect letters into a word and suggest others for it. Must be false for passwords.
 * @param corrects whether to replace a finished word if the engine is certain that another one was meant
 * @param learner null if nothing may be remembered about what is typed here
 * @param makesPeriods whether two quick spaces after a word make a period
 * @param wantsCapital whether the next word gets a capital after this text
 * @param remembersSteps whether [undo] can take back what is typed. Must be false for passwords.
 * @param offersNext whether to offer words before anything is typed for them, and to let the [learner] study the text
 * @param isQuestion whether the last sentence of a text, which has no mark yet, is certainly a question. Then a period
 *   after it becomes a question mark.
 * @param letters the letter keys, or null as long as they are not on the screen
 * @param glides whether to guess words from glides. Must be false for passwords.
 */
class TypingSession(
    field: TextTarget,
    private var engine: SuggestionEngine?,
    private val suggests: Boolean,
    private val corrects: () -> Boolean = { false },
    private val learner: Learner? = null,
    private val makesPeriods: () -> Boolean = { true },
    private val wantsCapital: (String) -> Boolean = { false },
    remembersSteps: Boolean = true,
    private val offersNext: () -> Boolean = { false },
    private val isQuestion: (String) -> Boolean = { false },
    private val letters: () -> KeyboardLayout? = { null },
    private val glides: Boolean = suggests,
    private val spacing: Spacing = Spacing.SENTENCES,
) {
    private val target = UndoLog(field, remembersSteps)

    /** The words that the last [undo] brought back. If the user goes on after that, they insist on them. */
    private var broughtBack = emptyList<String>()

    private val word = ArrayList<Touch>()

    /** The text before the word being typed. Read before the word is written, see [TextTarget.textBefore]. */
    private var before = ""

    /** The finished words right before the cursor or the word being typed, which the next ones can still change. */
    private val recent = ArrayDeque<RecentWord>()

    /** How to take back the changes that were made with the last key, the last one first. */
    private val undos = ArrayDeque<Undo>()

    /** Whether the last thing typed was a space that Flickwort added by itself, after a picked suggestion. */
    private var addedSpace = false

    /** Whether the last thing typed was a picked suggestion that has no space after it yet. */
    private var owesSpace = false
    private var lastSpaceMs = NEVER

    /** The word that was glided last, if nothing was typed since. The text field still shows it as being typed. */
    private var glided: Glided? = null

    /** The finished word that the cursor was put in, if nothing was typed since. */
    private var revisited: Revisited? = null

    /** What the selected mistake could be instead, if nothing was typed since [review]. */
    private var reviewed: List<String>? = null

    /** How the latest words came to be, the last one first. Only kept until the user leaves the text field. */
    private val history = ArrayDeque<PastWord>()
    private var slide: Slide? = null

    /** The text before the cursor after the last key. It is still here when the app has sent it and emptied the field. */
    private var latestText = ""

    /** The words that were typed since the learner has last studied the text. Some may not be in it any more. */
    private val unstudied = ArrayList<String>()

    /** The words that may come next, and the text that they were found for. */
    private var next: Next? = null

    /**
     * Up to [SUGGESTIONS] words for what is being typed, best first. If the first one is the [correction], the second
     * one is what was typed, so that it can be kept.
     */
    var suggestions: List<String> = emptyList()
        private set

    /** What the word being typed will be changed into when it is finished. */
    var correction: String? = null
        private set

    /** Whether a mistake is selected, so that [pick] replaces it. */
    val isReviewing get() = reviewed != null

    /** Whether there is something that [undo] can take back. */
    val canUndo get() = target.canUndo

    val isInWord get() = word.isNotEmpty()

    /**
     * A finished word that was [typed] or glided, and is [shown] that way or corrected.
     *
     * @param separator what follows it in the text
     */
    private class RecentWord(
        val typed: String,
        var shown: String,
        var separator: String,
        val touches: List<Touch> = emptyList(),
        val path: List<PathPoint> = emptyList(),
    ) {
        /** Whether the user made clear that it is right. */
        var isDecided = touches.isEmpty() && path.isEmpty()

        /** The tap on the space bar right after it, or null if something else follows. */
        var space: Touch? = null

        /** What the learner was told about it. */
        var noticed: String? = null

        fun finished() = if (isDecided) FinishedWord(shown) else FinishedWord(shown, touches, path)
    }

    /** The [words] that may follow the text [before]. */
    private class Next(val before: String, val words: List<String>)

    /** What a [word] was before the ones behind it changed it, and the text [before] it. */
    private class Revision(val word: RecentWord, val old: String, val before: String)

    /** What a new word has changed, the last word first, and the text [before] the new word with those changes. */
    private class Revisions(val before: String, val all: List<Revision>)

    /** The first of [words] is in the text, and the others may have been meant. */
    private class Glided(val words: List<String>, val before: String)

    /** [word] is around the cursor, with [left] of its characters before it. */
    private class Revisited(val word: String, val left: Int, val alternatives: List<String>)

    /**
     * A finished word as it is [shown], and what else may have been meant.
     *
     * @param original what it was before Flickwort or the user changed it
     */
    private class PastWord(
        val shown: String,
        val original: String?,
        val touches: List<Touch> = emptyList(),
        val alternatives: List<String> = emptyList(),
    )

    /** The text around the cursor when a slide began, and where that was, or null if the app doesn't say. */
    private class Slide(val deletes: Boolean, val position: Int?, val before: String, val after: String) {
        /** How many characters or words it has reached, for apps that don't say where the cursor is. */
        var reached = 0
    }

    /**
     * Right before the cursor, [written] was put in place of [original].
     *
     * @param change the word that was changed there, or null if it was only the mark behind the sentence
     */
    private class Undo(val written: String, val original: String, val change: Change?)

    /**
     * What [words] were before Flickwort changed them: [recent], and [past] if that is brought back.
     *
     * @param recent null if two words were joined, which are not judged again after that
     */
    private class Change(val words: List<String>, val past: PastWord, val recent: RecentWord?)

    /** Types the character of [touch], which already has the right case. */
    fun type(touch: Touch) {
        takeBackMark(touch.typed)
        target.edit(Kind.TYPED, joins = !startsStep(touch.typed)) { add(touch) }
    }

    private fun add(touch: Touch) {
        val belongsToWord = touch.typed.isLetterOrDigit() || touch.typed == '\'' && word.isNotEmpty()
        val hadAddedSpace = addedSpace
        // a letter after a glided word starts the next one
        val needsSpace = (glided != null || owesSpace) && touch.typed.isLetterOrDigit() && spacing != Spacing.NONE
        startKey()
        if (suggests && belongsToWord) {
            if (word.isEmpty()) before = target.textBefore(CONTEXT_LENGTH) + if (needsSpace) " " else ""
            if (needsSpace) {
                target.commit(" ")
                separate(" ")
            }
            // a selection is replaced by the composing text
            word += touch
            target.compose(typedWord())
        } else if (word.isNotEmpty() && touch.typed in FINISHES_WORD) {
            finishWord(touch.typed.toString())
        } else {
            if (word.isNotEmpty()) endWord()
            if (touch.typed in ENDS_JUDGED) endSentence()
            if (hadAddedSpace && touch.typed in CLOSES_WORD && target.textBefore(1) == " ") {
                target.deleteBefore(1)
                target.commit("${touch.typed} ")
                separate("${touch.typed} ")
                addedSpace = true // still the same one
            } else {
                val text = if (needsSpace) " ${touch.typed}" else touch.typed.toString()
                target.commit(text)
                separate(recent.lastOrNull()?.separator.orEmpty() + text)
            }
        }
        if (touch.typed == '.') chooseMark()
        refresh()
    }

    /** Turns the period that was just typed into a question mark, if it is behind a question. */
    private fun chooseMark() {
        val text = target.textNow(CONTEXT_LENGTH) ?: return
        val space = if (text.endsWith(' ')) " " else ""
        val sentence = text.removeSuffix(space).removeSuffix(".")
        val last = sentence.lastOrNull { !it.isWhitespace() } ?: return
        if (last in ENDS_SENTENCE || !isQuestion(sentence)) return
        target.mark()
        target.deleteBefore(1 + space.length)
        target.commit("?$space")
        undos += Undo("?$space", ".$space", change = null)
    }

    /**
     * Brings back the period that [chooseMark] has just changed, if [next] shows that it did not end the sentence, as in
     * "what is example.com" or "why...".
     */
    private fun takeBackMark(next: Char) {
        val mark = undos.lastOrNull()?.takeIf { it.change == null } ?: return
        if (next == '.' || next.isLetterOrDigit() && !mark.written.endsWith(' ')) target.undo()
    }

    /** Types an emoji, or a [text] that was copied. */
    fun insert(text: String) {
        if (text.isEmpty()) return
        target.edit(Kind.TYPED, joins = false) {
            val startsWord = !text.first().isWhitespace() && text.first() !in CLOSES_WORD
            val needsSpace = (glided != null || owesSpace) && startsWord && spacing != Spacing.NONE
            startKey()
            endWord()
            recent.clear()
            target.commit(if (needsSpace) " $text" else text)
            refresh()
        }
    }

    /** Whether [char] is the first one after a space, so that [undo] stops before it. */
    private fun startsStep(char: Char): Boolean {
        if (char.isWhitespace() || word.isNotEmpty()) return false
        if (glided != null) return char.isLetterOrDigit()
        return addedSpace && char !in CLOSES_WORD || !addedSpace && target.textBefore(1).all { it.isWhitespace() }
    }

    /**
     * Types the word that was drawn by gliding along [path], with a space before it if it needs one.
     *
     * @return whether there is such a word
     */
    fun glide(path: List<PathPoint>, capitals: Capitals): Boolean {
        val engine = engine?.takeIf { glides } ?: return false
        val text = if (word.isEmpty()) target.textBefore(CONTEXT_LENGTH) else before + (correction ?: typedWord())
        val needsSpace = when (spacing) {
            Spacing.SENTENCES -> word.isNotEmpty() || needsSpaceAfter(text)
            Spacing.WORDS -> text.isNotEmpty() && (text.last().isLetterOrDigit() || text.last().isSurrogate())
            Spacing.NONE -> false
        }
        val context = if (needsSpace) "$text " else text
        // the text field could not know about the space
        val atLeast = if (needsSpace && capitals == Capitals.NONE && wantsCapital(context)) Capitals.FIRST else capitals
        val words = engine.glide(path, atLeast, context, SUGGESTIONS)
        if (words.isEmpty()) return false
        target.edit(Kind.TYPED, joins = word.isNotEmpty()) {
            startKey()
            var textBefore = context
            if (word.isNotEmpty() && needsSpace) {
                textBefore = finishWord(" ")
                target.mark(kind = Kind.TYPED)
            } else if (word.isNotEmpty()) {
                endWord()
            } else if (needsSpace) {
                target.commit(" ")
                separate(" ")
            }
            val shown = words.first()
            val revisions = add(RecentWord(shown, shown, separator = "", path = path), textBefore)
            rewrite(revisions, missing = shown.length)
            undos.clear() // backspace is for the new word now
            target.compose(shown)
            glided = Glided(words, revisions.before)
            remember(PastWord(words.first(), original = null, alternatives = words))
            refresh()
        }
        return true
    }

    /**
     * Types a space, or turns the last one into a period if there were two quickly after each other.
     *
     * @param x where the space bar was hit, which can tell that a letter was meant
     */
    fun space(timeMs: Long, x: Float = Float.NaN, y: Float = Float.NaN) = target.edit(Kind.TYPED, joins = true) {
        val lastMs = lastSpaceMs
        startKey()
        if (word.isNotEmpty()) {
            finishWord(" ")
            recent.lastOrNull()?.space = Touch(x, y, timeMs, ' ')
            lastSpaceMs = timeMs
        } else {
            val before = target.textBefore(2)
            val isDouble = lastMs != NEVER && timeMs - lastMs <= DOUBLE_SPACE_MS
            if (suggests && isDouble && makesPeriods() && before.length == 2 && before[1] == ' ' && before[0].isLetterOrDigit()) {
                endSentence()
                target.mark(" ")
                target.deleteBefore(1)
                target.commit(". ")
                recent.clear()
                chooseMark()
            } else {
                target.commit(" ")
                separate(recent.lastOrNull()?.separator.orEmpty() + " ")
                lastSpaceMs = timeMs
            }
        }
        refresh()
    }

    fun newLine() = target.edit(Kind.TYPED, joins = true) {
        startKey()
        if (word.isNotEmpty()) {
            finishWord("\n")
        } else {
            endSentence()
            target.commit("\n")
        }
        recent.clear()
        refresh()
    }

    /** Deletes the last character, or takes back the change that was made with the last key. */
    fun backspace() = target.edit(Kind.DELETED, joins = true) {
        broughtBack = emptyList() // they may be about to be deleted
        val undo = undos.removeLastOrNull()
        val others = undos.toList()
        val hadGlided = glided != null
        startKey(keepsGlided = hadGlided)
        var keepsRecent = word.isNotEmpty()
        if (hadGlided) {
            glided = null
            history.removeFirstOrNull()
            recent.removeLastOrNull()
            keepsRecent = true
            target.commit("")
        } else if (undo != null && target.textBefore(undo.written.length) == undo.written) {
            target.mark()
            target.deleteBefore(undo.written.length)
            target.commit(undo.original)
            val change = undo.change
            if (change != null) {
                remember(change.past)
                change.recent?.let { it.shown = it.typed }
                change.recent?.isDecided = true
                change.words.forEach(::learn)
            }
            undos += others
            keepsRecent = change == null || change.recent != null
        } else if (word.isNotEmpty()) {
            word.removeAt(word.lastIndex)
            target.compose(typedWord())
        } else if (target.hasSelection()) {
            target.commit("")
        } else {
            val length = lastCharacterLength(target.textBefore(LONGEST_CHARACTER))
            if (length > 0) target.deleteBefore(length) else target.pressBackspace()
        }
        if (!keepsRecent) recent.clear()
        refresh()
    }

    /** Replaces the word being typed, or the one that the cursor was put in, with one of [suggestions]. */
    fun pick(suggestion: String) = target.edit(Kind.TYPED, joins = false) {
        val glided = glided
        val revisited = revisited
        val isReviewing = isReviewing
        startKey(keepsGlided = true)
        if (isReviewing) {
            target.commit(suggestion) // the mistake is selected
            return@edit refresh()
        }
        this.glided = null
        val typed = typedWord()
        if (word.isEmpty() && glided == null) before = target.textBefore(CONTEXT_LENGTH) // it is one of the next words
        if (revisited != null) {
            target.deleteBefore(revisited.left)
            target.deleteAfter(revisited.word.length - revisited.left)
            target.commit(suggestion)
            recent.clear()
            remember(PastWord(suggestion, revisited.word, alternatives = revisited.alternatives))
            return@edit refresh()
        }
        val others = glided?.words.orEmpty()
        remember(PastWord(suggestion, glided?.words?.first() ?: typed.ifEmpty { null }, word.toList(), others))
        if (correction != null && suggestion == typed) learn(plainForm(typed, before))
        if (glided != null) recent.removeLastOrNull() // it is added again
        val separator = if (spacing == Spacing.SENTENCES) " " else ""
        val revisions = add(RecentWord(suggestion, suggestion, separator), glided?.before ?: before) // the user has decided
        word.clear()
        if (spacing == Spacing.SENTENCES) {
            target.commit("$suggestion ")
            addedSpace = true
        } else {
            target.commit(suggestion)
            owesSpace = true
        }
        rewrite(revisions)
        refresh()
    }

    /** Selects a mistake that is anywhere in the text, and offers [alternatives] for it. */
    fun review(start: Int, end: Int, alternatives: List<String>) {
        startKey()
        endWord()
        target.select(start, end)
        reviewed = alternatives.take(SUGGESTIONS)
        refresh()
    }

    /** Leaves the last mistake and puts the cursor at [position]. */
    fun endReview(position: Int) {
        startKey()
        target.select(position, position)
        refresh()
    }

    /**
     * Takes back the last step: a word, a correction, or what was deleted in a row. Further calls take back the ones
     * before.
     */
    fun undo() {
        broughtBack = emptyList() // the user only passed them on the way back
        startKey()
        endWord()
        broughtBack = target.undo().orEmpty()
        revisit()
        refresh()
    }

    /** Keeps the word being typed as it is and starts over, for example because the cursor was moved. */
    fun finish() {
        startKey()
        endWord()
        study()
        target.check()
        refresh(showsNext = false) // the cursor may be anywhere by now, see [revisit]
    }

    /** The text field is gone, or it is another one by now. */
    fun leave() = study()

    /** Offers words for where the cursor is before anything was typed. */
    fun start() = refresh()

    /** Lets the learner see what was typed. The text field may have been emptied already. */
    private fun study() {
        if (unstudied.isEmpty() && word.isEmpty()) return
        if (offersNext()) learner?.study(latestText, unstudied + listOf(typedWord()).filter { it.isNotEmpty() })
        unstudied.clear()
        next = null
    }

    /**
     * Goes on with the [engine] and the keys of another language, even in the middle of a word.
     *
     * @param letters its letter keys, which may be in other places than the ones that were tapped so far
     */
    fun switchTo(engine: SuggestionEngine?, letters: KeyboardLayout?) {
        this.engine = engine
        next = null
        recent.clear() // their taps were on the old keys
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
        if (shown.none { it.isLetter() } || shown.any { it.isDigit() } || shown.length > LONGEST_WORD || isAttached(before)) {
            return refresh()
        }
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

    /**
     * A finger starts to slide to move the cursor, or to delete words if [deletes] is true. Returns false if the app
     * doesn't allow that.
     */
    fun startSlide(deletes: Boolean = false): Boolean {
        startKey()
        endWord()
        target.check()
        refresh(showsNext = false) // what is slid over is not studied yet, because it may be deleted
        val position = target.cursorPosition()
        if (position != null && target.hasSelection()) target.select(position, position)
        val before = target.textBefore(SLIDE_LENGTH)
        if (position == null && deletes && (before.isEmpty() || target.hasSelection())) return false
        slide = Slide(deletes, position, before, target.textAfter(SLIDE_LENGTH))
        return true
    }

    /** Puts the cursor this many [characters] after where it was when the slide began, or before if negative. */
    fun slideCursor(characters: Int) {
        val slide = slide ?: return
        if (slide.position == null) {
            target.pressArrows(characters - slide.reached)
            slide.reached = characters
            return
        }
        val change = if (characters < 0) -lengthOfLast(-characters, slide.before) else lengthOfFirst(characters, slide.after)
        target.select(slide.position + change, slide.position + change)
    }

    /**
     * Selects this many [words] before where the cursor was when the slide began. If the app doesn't say where that is,
     * they are only deleted in the end.
     */
    fun slideWords(words: Int) {
        val slide = slide ?: return
        slide.reached = words
        if (slide.position == null) return
        target.select(slide.position - lengthOfLastWords(words, slide.before), slide.position)
    }

    /** The finger was lifted. Deletes the words that [slideWords] has reached, if there are any. */
    fun endSlide() {
        val ended = slide ?: return
        slide = null
        val length = if (ended.deletes) lengthOfLastWords(ended.reached, ended.before) else 0
        if (length == 0) {
            study()
            if (ended.position != null) revisit()
            return refresh()
        }
        // selected again, because a late report from the app can say that nothing is
        if (ended.position != null) target.select(ended.position - length, ended.position)
        target.edit(Kind.DELETED, joins = false) {
            if (ended.position != null) target.commit("") else target.deleteBefore(length)
            refresh()
        }
    }

    /** Puts everything back to where it was when the slide began. */
    fun cancelSlide() {
        slide?.position?.let { target.select(it, it) }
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
        broughtBack.forEach(::learn)
        broughtBack = emptyList()
        revisited = null
        reviewed = null
        addedSpace = false
        owesSpace = false
        lastSpaceMs = NEVER
        undos.clear()
    }

    /** Ends the word being typed, if there is one, without changing it. */
    private fun endWord() {
        recent.clear()
        if (word.isEmpty()) return
        unstudied += typedWord()
        word.clear()
        target.finishComposing()
    }

    /**
     * Ends the word being typed with [separator], and corrects it and the ones before if that is called for.
     *
     * @return the text before the cursor after that
     */
    private fun finishWord(separator: String): String {
        rejoined()?.let { return finishRejoined(it, separator) }
        val typed = typedWord()
        val shown = correction ?: typed
        val plain = plainForm(typed, before)
        val touches = word.toList()
        val isAttached = isAttached(before)
        val finished = RecentWord(typed, shown, separator, if (isAttached) emptyList() else touches)
        val revisions = add(finished, before)
        word.clear()
        remember(PastWord(shown, typed.takeIf { it != shown }, touches))
        if (shown != typed) {
            target.mark(separator, corrected = listOf(plain))
            target.commit(shown + separator)
            undos += Undo(shown + separator, typed + separator, Change(listOf(plain), PastWord(typed, shown, touches), finished))
        } else {
            target.finishComposing()
            target.commit(separator)
            if (!isAttached && engine?.knows(typed) == false) {
                learner?.notice(plain)
                finished.noticed = plain
            }
        }
        rewrite(revisions)
        separate(separator)
        return revisions.before + shown + separator
    }

    /** What the word before and the one being typed should be if the space between them was a slip, or null if it was not. */
    private fun rejoined(): String? {
        val first = recent.lastOrNull() ?: return null
        val space = first.space ?: return null
        if (first.isDecided || !corrects() || !before.endsWith(textOf(recent))) return null
        return engine?.rejoin(first.touches, space, word, before.dropLast(first.shown.length + first.separator.length))
    }

    /**
     * Ends the word being typed with [separator], and puts [text] in place of it and the word before.
     *
     * @return the text before the cursor after that
     */
    private fun finishRejoined(text: String, separator: String): String {
        val first = recent.removeLast()
        val second = typedWord()
        val old = first.shown + first.separator + second
        val start = before.dropLast(first.shown.length + first.separator.length)
        // the first one may have been corrected before, and that was not what the user wanted either
        val typed = listOfNotNull(plainForm(first.typed, start).takeIf { first.shown == first.typed }, plainForm(second, before))
        first.noticed?.let { learner?.unnotice(it) }
        word.clear()
        target.finishComposing()
        target.mark(separator, corrected = typed)
        target.deleteBefore(old.length)
        target.commit(text + separator)
        undos += Undo(text + separator, old + separator, Change(typed, PastWord(second, null), recent = null))

        val words = text.split(' ')
        words.dropLast(1).forEach { word ->
            remember(PastWord(word, first.shown))
            recent += RecentWord(word, word, " ")
        }
        remember(PastWord(words.last(), if (words.size == 1) old else second))
        val revisions = add(RecentWord(words.last(), words.last(), separator), start + text.dropLast(words.last().length))
        rewrite(revisions)
        separate(separator)
        return revisions.before + words.last() + separator
    }

    /**
     * Adds [word] to the [recent] ones and judges those again, now that it follows them. The text field still has to be
     * changed after this, see [rewrite].
     *
     * @param before the text before the word
     */
    private fun add(word: RecentWord, before: String): Revisions {
        if (!before.endsWith(textOf(recent))) recent.clear() // something else has changed the text
        val start = before.removeSuffix(textOf(recent))
        recent += word
        val ends = word.separator.firstOrNull()?.let { it in ENDS_JUDGED } == true
        if (!corrects() || recent.size == 1 && !ends) return Revisions(before, emptyList())
        return judge(start, ends)
    }

    /** Judges the [recent] words again now that the sentence ends after them, and puts what changed into the text. */
    private fun endSentence() {
        val text = textOf(recent)
        val textBefore = target.textBefore(CONTEXT_LENGTH)
        if (recent.isEmpty() || !corrects() || glided != null || !textBefore.endsWith(text)) return
        rewrite(judge(textBefore.removeSuffix(text), ends = true))
    }

    /**
     * Judges the [recent] words again. The text field still has to be changed after this, see [rewrite].
     *
     * @param start the text before the first of them
     * @param ends whether the sentence ends after the last one, which is only judged then
     */
    private fun judge(start: String, ends: Boolean): Revisions {
        val changes = engine?.revise(recent.map { it.finished() }, start, ends).orEmpty()
        val changed = recent.zip(changes).filter { (word, new) -> new != null && new != word.shown }
        val old = changed.map { (word, new) -> word.shown.also { word.shown = new!! } }
        val all = changed.zip(old) { (word, _), old ->
            Revision(word, old, start + textOf(recent.takeWhile { it !== word }))
        }
        return Revisions(start + textOf(recent.dropLast(1)), all.reversed())
    }

    private fun textOf(words: List<RecentWord>) = words.joinToString("") { it.shown + it.separator }

    /**
     * Puts [revisions] into the text before the cursor.
     *
     * @param missing how many characters of the last word are not there yet
     */
    private fun rewrite(revisions: Revisions, missing: Int = 0) {
        val first = revisions.all.lastOrNull()?.word
        val changed = recent.dropWhile { it !== first }
        val text = textOf(changed)
        if (first != null) {
            val typed = revisions.all.filter { it.word.shown != it.word.typed }.map { plainForm(it.word.typed, it.before) }
            target.mark(changed.last().shown.takeLast(missing), corrected = typed)
            val longer = revisions.all.sumOf { it.word.shown.length - it.old.length }
            target.deleteBefore(text.length - longer - missing)
            target.commit(text.dropLast(missing))
        }
        for (revision in revisions.all) {
            val word = revision.word
            remember(PastWord(word.shown, word.typed.takeIf { it != word.shown }, word.touches))
            // if this already brought back what was typed, there is nothing to undo
            if (word.shown == word.typed) continue
            // when this one is undone, the ones before it have been, and the ones behind it have not
            val rest = textOf(recent.dropWhile { it !== word }).removePrefix(word.shown)
            val past = PastWord(word.typed, word.shown, word.touches)
            undos += Undo(word.shown + rest, word.typed + rest, Change(listOf(plainForm(word.typed, revision.before)), past, word))
        }
        while (recent.size > MOST_RECENT) recent.removeFirst()
    }

    /** Remembers that [separator] is behind the last word. Anything but a space or a comma ends what belongs together. */
    private fun separate(separator: String) {
        if (separator.trimEnd(' ') !in JOINS_WORDS || separator.count { it == ' ' } > 1) return recent.clear()
        recent.lastOrNull()?.let {
            it.separator = separator
            it.space = null
        }
    }

    /** The user insists on [word]. A word that is listed is only right in this sentence, and may be a slip in others. */
    private fun learn(word: String) {
        if (engine?.knows(word) != true) learner?.learn(word)
    }

    private fun remember(past: PastWord) {
        if (past.shown == past.original) return remember(PastWord(past.shown, null, past.touches, past.alternatives))
        unstudied += past.shown
        history.addFirst(past)
        if (history.size > MOST_HISTORY) history.removeLast()
    }

    private fun typedWord() = word.joinToString("") { it.typed.toString() }

    /** @param showsNext whether to offer the next words if there is nothing else */
    private fun refresh(showsNext: Boolean = true) {
        val engine = engine
        correction = null
        if (target.isEditing) target.textNow(STUDIED_LENGTH)?.let { latestText = it }
        if (word.isEmpty() || engine == null) {
            if (unstudied.size >= MOST_UNSTUDIED) study()
            suggestions = glided?.words ?: reviewed ?: revisited?.alternatives ?: if (showsNext) nextWords() else emptyList()
            return
        }
        val typed = typedWord()
        val found = engine.suggest(word, before, SUGGESTIONS)
        if (corrects() && !isAttached(before)) correction = found.correction
        suggestions = (listOfNotNull(correction, typed.takeIf { correction != null }) + found.words)
            .distinct()
            .take(SUGGESTIONS)
    }

    /** The words that may come after the text before the cursor, if a new one can start there. */
    private fun nextWords(): List<String> {
        val engine = engine
        if (engine == null || !suggests || !offersNext() || target.hasSelection()) return emptyList()
        val text = target.textNow(CONTEXT_LENGTH) ?: return emptyList()
        if (text.lastOrNull()?.isWhitespace() == false) return emptyList()
        next?.let { if (it.before == text) return it.words }
        val words = engine.next(text, if (wantsCapital(text)) Capitals.FIRST else Capitals.NONE, SUGGESTIONS)
        next = Next(text, words)
        return words
    }

    companion object {
        const val SUGGESTIONS = 3
        private const val NEVER = Long.MIN_VALUE
        private const val DOUBLE_SPACE_MS = 700
        private const val CONTEXT_LENGTH = 200
        private const val LONGEST_CHARACTER = 64
        private const val LONGEST_WORD = 40
        private const val MOST_HISTORY = 100

        /** How much text to study, and after how many words at the latest. They have to fit into that text. */
        private const val STUDIED_LENGTH = 400
        private const val MOST_UNSTUDIED = 40

        /** How many words to judge again when the next one is there. The engine looks at three at a time. */
        private const val MOST_RECENT = 4

        /** What can be between words that belong together, apart from a space. */
        private val JOINS_WORDS = setOf("", ",")

        /** How far one slide can go. */
        private const val SLIDE_LENGTH = 2000
        private const val CLOSES_WORD = ".,!?;:)"
        private const val FINISHES_WORD = "$CLOSES_WORD\"”"
        private const val BEFORE_WORD = "\"“”„'‘([{¿¡*~…!?,;:—–"

        /** Follows characters that are also shown as text otherwise, such as a heart. */
        private const val EMOJI_STYLE = '\uFE0F'

        /** Follows a number to put it on a key. */
        private const val KEYCAP = '\u20E3'

        private const val ENDS_SENTENCE = ".!?…:\n"

        /** What ends a sentence for sure, so that its last word is judged again. */
        private const val ENDS_JUDGED = ".!?…\n"

        /** Whether a word after [before] is part of something longer, like a web address or a hashtag. */
        private fun isAttached(before: String) =
            before.isNotEmpty() && !before.last().isWhitespace() && before.last() !in BEFORE_WORD && !endsWithEmoji(before)

        /** Whether the last character of [text] is an emoji, or another one that is not for writing words. */
        private fun endsWithEmoji(text: String): Boolean {
            if (text.isEmpty()) return false
            val last = text.codePointBefore(text.length)
            return last == EMOJI_STYLE.code || last == KEYCAP.code || last > 0xFFFF && !Character.isLetterOrDigit(last)
        }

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
                last.isLetterOrDigit() || endsWithEmoji(text) -> true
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
