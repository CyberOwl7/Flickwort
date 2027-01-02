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

/** When backspace brings back what was typed, after Flickwort has changed the word before the cursor. */
enum class TakesBack {
    /** The first press deletes what is behind the word, so that something else can go there. The second one brings it back. */
    SECOND_PRESS,

    /** Right away. This is also how earlier words come back, and how commas go again. */
    FIRST_PRESS,

    /** Backspace only deletes. */
    NEVER,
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
 * @param missingCommas where commas are certainly missing in a text that ends with a finished word: the places of the
 *   spaces that they belong before, in order
 * @param mends whether to change words that are certainly wrong in the sentence, also long after they were typed
 * @param letters the letter keys, or null as long as they are not on the screen
 * @param glides whether to guess words from glides. Must be false for passwords.
 * @param background where the engine works, or null to wait for it
 * @param shortcuts returns the text that the user has set for what was typed, or null if there is none
 * @param expands whether a finished word is replaced with that text. Otherwise the text is only offered.
 * @param takesBack when [backspace] takes back a change instead of deleting
 * @param language learns what is written, or null if this is no text field for prose
 * @param reporter null if nobody wants to know how well this works, or if nothing may be remembered about what is typed
 */
class TypingSession(
    field: TextTarget,
    engine: SuggestionEngine?,
    private val suggests: Boolean,
    private val corrects: () -> Boolean = { false },
    private val learner: Learner? = null,
    private val makesPeriods: () -> Boolean = { true },
    private val wantsCapital: (String) -> Boolean = { false },
    remembersSteps: Boolean = true,
    private val offersNext: () -> Boolean = { false },
    private val isQuestion: (String) -> Boolean = { false },
    private val missingCommas: (String) -> List<Int> = { emptyList() },
    private val mends: () -> Boolean = { false },
    private val letters: () -> KeyboardLayout? = { null },
    private val glides: Boolean = suggests,
    private val spacing: Spacing = Spacing.SENTENCES,
    private val background: Background? = null,
    private val shortcuts: (String) -> String? = { null },
    private val expands: () -> Boolean = { false },
    private val takesBack: () -> TakesBack = { TakesBack.FIRST_PRESS },
    reporter: Reporter? = null,
    private val language: LanguageLock? = null,
) {
    private val questions = Questions(background)
    private var ownEngine = engine
    private val engine get() = if (ownEngine == null) null else questions.prepared ?: ownEngine
    private val givenReporter = reporter
    private val reporter get() = givenReporter?.takeIf { ownEngine?.teaches != false }
    private val target = UndoLog(field, remembersSteps)

    /** The words that the last [undo] brought back. If the user goes on after that, they insist on them. */
    private var broughtBack = emptyList<String>()

    /** The corrections that were taken back with the last key. If the user goes on after that, they were wrong. */
    private var undone = emptyList<Correction>()

    /** The word that the user may be fixing by hand. Only if there is a [reporter]. */
    private var mending: Mending? = null

    private val word = ArrayList<Touch>()

    /** The text before the word being typed. Read before the word is written, see [TextTarget.textBefore]. */
    private var before = ""

    /** The finished words right before the cursor or the word being typed, which the next ones can still change. */
    private val recent = ArrayDeque<RecentWord>()

    /** What was before each comma that Flickwort has added to this sentence. If one is gone, the user doesn't want it. */
    private val addedCommas = HashSet<String>()

    /** Where in the text field the words begin that were typed in one go up to the cursor. Only those are changed later. */
    private var typedFrom: Int? = null

    /** The places in this sentence where [mend] has changed something. If that is gone, the user doesn't want it. */
    private val mended = HashSet<String>()

    /** The words that the user has picked or brought back in this sentence, in lowercase. [mend] leaves them alone. */
    private val insisted = HashSet<String>()

    /** How to take back the changes that were made with the last key, the last one first. */
    private val undos = ArrayDeque<Undo>()

    /** The sentence behind which the user has deleted a question mark that was a period. It gets none again. */
    private var unasked: String? = null

    /** Whether the last thing typed was a space that Flickwort added by itself, after a picked suggestion. */
    private var addedSpace = false

    /** Whether the last thing typed was a picked suggestion that has no space after it yet. */
    private var owesSpace = false
    private var lastSpaceMs = NEVER

    /** The word that was glided last, if nothing was typed since. The text field still shows it as being typed. */
    private var glided: Glided? = null

    /** What the finger is drawing right now, if it may be several words. */
    private var draft: Draft? = null

    /** The finished word that the cursor was put in, if nothing was typed since. */
    private var revisited: Revisited? = null

    /** How the latest words came to be, the last one first. Only kept until the user leaves the text field. */
    private val history = ArrayDeque<PastWord>()
    private var slide: Slide? = null

    /** What the last slide has selected, if it did, so that the next one can go on from there. */
    private var selection: Selection? = null

    /** The words that the user has hidden here, in lowercase. The engine only leaves them out of what it finds from then on. */
    private val hidden = HashSet<String>()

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

    /**
     * Whether the last key waits for the engine before it changes the text. The next one can come at any time: everything
     * here makes the one that waits take effect first.
     */
    val isWaiting get() = questions.isWaiting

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

    /**
     * Where a glided word goes, and what it needs there.
     *
     * @param before the text before it, with the space in front of it if it [needsSpace]
     * @param replaced the word around the cursor that it takes the place of, if there is one
     * @param stepsBack whether it goes in front of the space before the cursor
     * @param position where the cursor was, if the app says
     */
    private class Gap(
        val before: String,
        val capitals: Capitals,
        val needsSpace: Boolean,
        val replaced: WordAtCursor?,
        val stepsBack: Boolean,
        val position: Int?,
    )

    /** The first of [words] is in the text, and the others may have been meant. */
    private class Glided(val words: List<String>, val before: String)

    /**
     * [word] is around the cursor, with [left] of its characters before it.
     *
     * @param touches the taps that it came from, or could have come from
     * @param before the text before it
     * @param known what else it was or could have been
     */
    private class Revisited(val word: String, val left: Int, val touches: List<Touch>, val before: String, val known: List<String>) {
        /** Null as long as the engine is asked. */
        var alternatives: List<String>? = null
    }

    /** The word around the cursor, which has [left] before it and [right] behind it, and the text [before] all of that. */
    private class WordAtCursor(val before: String, val left: String, val right: String) {
        val text get() = left + right
    }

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
        val isGlided: Boolean = false,
    )

    /**
     * The text around the cursor when a slide began, and where that was, or null if the app doesn't say.
     *
     * @param anchor the other end of what the slide selects, or null if it only moves the cursor or deletes
     */
    private class Slide(val deletes: Boolean, val position: Int?, val before: String, val after: String, val anchor: Int? = null) {
        /** How many characters or words it has reached, for apps that don't say where the cursor is. */
        var reached = 0
    }

    /** Text that is selected from [start] to [end]. The cursor is at the start if the user went [backwards]. */
    private data class Selection(val start: Int, val end: Int, val backwards: Boolean)

    /** A finished word, with [touches], that is followed by [space] and that [before] is the text before. */
    private class Doubtful(val touches: List<Touch>, val space: Touch, val before: String) {
        /** What it and the word after it should be if the space is a slip, or null if it is not. */
        fun rejoin(engine: SuggestionEngine, second: List<Touch>) = engine.rejoin(touches, space, second, before)
    }

    /**
     * Right before the cursor, [written] was put in place of [original].
     *
     * @param change the word that was changed there, or null if no word was
     * @param isMark whether it is the mark behind the sentence
     * @param commas the words that got a comma behind them
     * @param isLast whether the change is right before the separator that was typed, and not further back
     * @param isBare whether that separator is deleted already, so that the cursor is right behind the change
     */
    private class Undo(
        val written: String,
        val original: String,
        val change: Change?,
        val isMark: Boolean = false,
        val commas: List<RecentWord> = emptyList(),
        val isLast: Boolean = false,
        val isBare: Boolean = false,
    ) {
        /** The same once the separator is deleted. */
        fun bare() = Undo(written.dropLast(1), original.dropLast(1), change, isLast = true, isBare = true)
    }

    /**
     * A [correction], and what follows from bringing back what was typed: [recent] and [past].
     *
     * @param correction null if the user's own shortcut was expanded
     * @param recent null if two words were joined, which are not judged again after that
     */
    private class Change(val correction: Correction?, val past: PastWord, val recent: RecentWord?)

    /** Types the character of [touch], which already has the right case. */
    fun type(touch: Touch) {
        settle()
        val key = {
            takeBackMark(touch.typed)
            target.edit(Kind.TYPED, joins = { !startsStep(touch.typed, it) }) { add(touch) }
        }
        when {
            touch.typed !in FINISHES_WORD -> key()
            word.isEmpty() && touch.typed in ENDS_JUDGED -> ending(key)
            else -> finishing(touch.typed.toString(), key)
        }
    }

    /** Lets the last key take effect now if it [isWaiting]. */
    fun settle() = questions.settle()

    /** Runs [key], which finishes the word being typed with [separator], as soon as it is known what that changes. */
    private fun finishing(separator: String, key: () -> Unit) {
        val engine = engine
        if (engine == null || word.isEmpty() || ownExpansion() != null) return key()
        val (before, touches, typed) = Triple(before, word.toList(), typedWord())
        val earlier = recentIn(before)
        val (words, start) = earlier.map { it.finished() } to before.removeSuffix(textOf(earlier))
        val doubtful = doubtfulIn(before)
        val (corrects, ends, mends) = Triple(corrects(), endsJudged(separator), mends())
        // the same questions as in refresh(), finishWord(), finishRejoined(), judge() and mend()
        questions.prepare(engine, { prepared ->
            val found = correctionIn(prepared.suggest(touches, before, SUGGESTIONS), before).takeIf { corrects }
            val joined = if (corrects) doubtful?.rejoin(prepared, touches) else null
            val all = if (joined != null) {
                words.dropLast(1) + rejoinedWords(joined, separator).map { it.finished() }
            } else {
                if (found == null && !isAttached(before)) isNew(prepared, typed, before)
                words + finished(typed, found ?: typed, separator, touches, before).finished()
            }
            val revised = if (corrects && (all.size > 1 || ends)) prepared.revise(all, start, ends) else emptyList()
            if (corrects && mends) {
                val gaps = earlier.dropLast(if (joined != null) 1 else 0).map { it.separator }
                val last = if (joined != null) rejoinedWords(joined, separator).map { it.separator } else listOf(separator)
                prepared.mend(start + joined(all, revised, gaps + last), ends)
            }
        }, key)
    }

    /** The text of [words] with what was [revised] in them, each followed by one of [separators]. */
    private fun joined(words: List<FinishedWord>, revised: List<String?>, separators: List<String>) =
        words.indices.joinToString("") { (revised.getOrNull(it) ?: words[it].shown) + separators[it] }

    /** The same for a [key] that ends the sentence behind a word that is finished already, or glided. */
    private fun ending(key: () -> Unit) {
        val engine = engine?.takeIf { corrects() } ?: return key()
        questions.answer()
        val text = target.textBefore(CONTEXT_LENGTH)
        val earlier = recentIn(text)
        val (words, start, mends) = Triple(earlier.map { it.finished() }, text.removeSuffix(textOf(earlier)), mends())
        val separators = earlier.map { it.separator }
        questions.prepare(engine, { prepared ->
            val revised = if (words.isEmpty()) emptyList() else prepared.revise(words, start, ends = true)
            if (mends) prepared.mend(start + joined(words, revised, separators), ends = true)
        }, key)
    }

    private fun add(touch: Touch) {
        val belongsToWord = touch.typed.isLetterOrDigit() || touch.typed == '\'' && word.isNotEmpty()
        val hadAddedSpace = addedSpace
        // a letter after a glided word starts the next one
        val needsSpace = (glided != null || owesSpace) && touch.typed.isLetterOrDigit() && spacing != Spacing.NONE
        startKey()
        if (suggests && belongsToWord) {
            if (word.isEmpty()) {
                unasked = null
                before = target.textBefore(CONTEXT_LENGTH) + if (needsSpace) " " else ""
                if (!needsSpace) startMending(isTyping = true)
                if (!needsSpace && touch.typed.isLetter()) resumeWord()
                startTyped()
            }
            if (needsSpace) {
                target.commit(" ")
                separate(" ")
                before = addCommas(before)
            }
            // a selection is replaced by the composing text
            word += touch
            target.compose(typedWord())
        } else if (word.isNotEmpty() && touch.typed in FINISHES_WORD) {
            finishWord(touch.typed.toString())
        } else {
            if (word.isNotEmpty()) endWord(isSplit = true)
            mending = null
            if (touch.typed in ENDS_JUDGED) {
                endSentence()
                target.textNow(CONTEXT_LENGTH)?.let { mend(it, ends = true) }
            }
            target.textNow(CONTEXT_LENGTH)?.let(::addCommas) // the last word may have been glided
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

    /**
     * Goes on with the word that ends at the cursor, for example after its end was deleted, so that all of it is judged and
     * not only what is added now.
     */
    private fun resumeWord() {
        if (!corrects() || spacing != Spacing.SENTENCES || target.hasSelection()) return
        val start = before.takeLastWhile { it.isLetter() || it == '\'' }.trimStart('\'')
        val rest = before.dropLast(start.length)
        if (start.isEmpty() || start.length > LONGEST_WORD || isAttached(rest)) return
        if (target.textAfter(1).any { it.isLetterOrDigit() }) return
        // if Flickwort has changed this word, the user is putting it right
        if (start.lowercase() in insisted || history.find { it.shown.startsWith(start) }?.original != null) return
        target.finishComposing() // an app that has restarted the keyboard can still show the start as being typed
        target.deleteBefore(start.length)
        word += tapsFor(start)
        before = rest
    }

    /** Turns the period that was just typed into a question mark, if it is behind a question. */
    private fun chooseMark() {
        val text = target.textNow(CONTEXT_LENGTH) ?: return
        val space = if (text.endsWith(' ')) " " else ""
        val sentence = text.removeSuffix(space).removeSuffix(".")
        val last = sentence.lastOrNull { !it.isWhitespace() } ?: return
        if (last in ENDS_SENTENCE || sentence == unasked || !isQuestion(sentence)) return
        target.mark()
        target.deleteBefore(1 + space.length)
        target.commit("?$space")
        undos += Undo("?$space", ".$space", change = null, isMark = true)
    }

    /**
     * Brings back the period that [chooseMark] has just changed, if [next] shows that it did not end the sentence, as in
     * "what is example.com" or "why...".
     */
    private fun takeBackMark(next: Char) {
        val mark = undos.lastOrNull()?.takeIf { it.isMark } ?: return
        if (next == '.' || next.isLetterOrDigit() && !mark.written.endsWith(' ')) target.undo()
    }

    /** Types an emoji, or a [text] that was copied. */
    fun insert(text: String) {
        settle()
        if (text.isEmpty()) return
        target.edit(Kind.TYPED, joins = false) {
            val startsWord = !text.first().isWhitespace() && text.first() !in CLOSES_WORD
            val needsSpace = (glided != null || owesSpace) && startsWord && spacing != Spacing.NONE
            startKey()
            endWord(isSplit = true)
            mending = null
            recent.clear()
            typedFrom = null
            target.commit(if (needsSpace) " $text" else text)
            refresh()
        }
    }

    /** Whether [char], behind [textBefore], is the first one after a space, so that [undo] stops before it. */
    private fun startsStep(char: Char, textBefore: String): Boolean {
        if (char.isWhitespace() || word.isNotEmpty()) return false
        if (glided != null) return char.isLetterOrDigit()
        return addedSpace && char !in CLOSES_WORD || !addedSpace && textBefore.lastOrNull()?.isWhitespace() != false
    }

    /**
     * Types the word that was drawn by gliding along [path], with a space before it if it needs one. If the cursor is
     * inside a finished word, the new one takes its place.
     *
     * @param onWord called when it is there, if there is such a word
     */
    fun glide(path: List<PathPoint>, capitals: Capitals, onWord: () -> Unit = {}) {
        settle()
        val engine = engine?.takeIf { glides } ?: return
        questions.answer()
        val gap = gapFor(capitals)
        val draft = draft
        val last = draft?.reading
        val (context, atLeast) = gap.before to gap.capitals
        if (gap.replaced != null || gap.stepsBack) recent.clear()
        // a word that is being typed is finished first, which can change the ones before
        val text = if (gap.needsSpace) context.dropLast(1) else context
        val earlier = if (word.isEmpty()) recentIn(text) else emptyList()
        val (finished, start) = earlier.map { it.finished() } to text.removeSuffix(textOf(earlier))
        val (asksAgain, mends) = (finished.isNotEmpty() && corrects()) to (corrects() && mends())
        val gaps = earlier.map { it.separator }
        var sentence: List<Draft.Word>? = null
        var alternatives = emptyList<String>()
        questions.prepare(engine, { prepared ->
            val drawn = if (last == null) null else draft.read(prepared, last, path).words.takeIf { it.size > 1 }
            if (drawn != null) {
                val before = context + drawn.dropLast(1).joinToString("") { it.text + it.separator }
                val others = if (atLeast == Capitals.ALL) atLeast else Capitals.NONE
                alternatives = prepared.glide(drawn.last().path, others, before, SUGGESTIONS)
                sentence = drawn
                if (mends) prepared.mend(before + drawn.last().text, ends = false)
            } else {
                val shown = prepared.glide(path, atLeast, context, SUGGESTIONS).firstOrNull() ?: return@prepare
                val all = finished + FinishedWord(shown, path = path)
                val revised = if (asksAgain) prepared.revise(all, start, ends = false) else emptyList()
                // the space is only added to the text now
                val spaced = if (gap.needsSpace && gaps.isNotEmpty()) gaps.dropLast(1) + " " else gaps
                val first = if (gap.needsSpace && gaps.isEmpty()) "$start " else start
                if (mends) prepared.mend(first + joined(all, revised, spaced + ""), ends = false)
            }
        }) {
            this.draft = null
            background?.onDraft()
            val drawn = sentence
            val words = if (drawn != null) emptyList() else this.engine?.glide(path, atLeast, context, SUGGESTIONS).orEmpty()
            // if the cursor was moved in the meantime, there is another word around it now
            val isStillThere = gap.replaced == null && !gap.stepsBack || target.expectedPosition() == gap.position
            if ((drawn != null || words.isNotEmpty()) && isStillThere) {
                if (gap.stepsBack && gap.position != null) target.select(gap.position - 1, gap.position - 1)
                if (drawn != null) writeAll(drawn, alternatives, gap) else write(words, path, gap)
                onWord()
            }
        }
    }

    /** Where the next glided word goes. */
    private fun gapFor(capitals: Capitals): Gap {
        val position = target.expectedPosition()
        val around = if (word.isEmpty() && glided == null && !target.hasSelection()) wordAtCursor() else null
        val replaced = around?.takeIf(::isReplacedByGlide)
        // right before a word, the new one goes in front of the space that is there, so that both have one
        val stepsBack = replaced == null && around != null && around.left.isEmpty() && around.right.isNotEmpty() &&
            around.before.endsWith(' ') && spacing != Spacing.NONE && position != null
        val text = when {
            replaced != null -> replaced.before
            stepsBack -> around.before.dropLast(1)
            around != null -> around.before + around.left
            word.isEmpty() -> target.textBefore(CONTEXT_LENGTH)
            else -> before + (correction ?: typedWord())
        }
        val needsSpace = stepsBack || replaced == null && when (spacing) {
            Spacing.SENTENCES -> word.isNotEmpty() || needsSpaceAfter(text)
            Spacing.WORDS -> text.isNotEmpty() && (text.last().isLetterOrDigit() || text.last().isSurrogate())
            Spacing.NONE -> false
        }
        val context = if (needsSpace) "$text " else text
        // the text field could not know about the space, or that the start of the word is what counts
        val startsElsewhere = needsSpace || replaced != null
        val atLeast = if (startsElsewhere && capitals == Capitals.NONE && wantsCapital(context)) Capitals.FIRST else capitals
        return Gap(context, atLeast, needsSpace, replaced, stepsBack, position)
    }

    /**
     * Reads a stroke of maybe several words while the finger still draws it, and calls [Background.onDraft] when there is
     * something new in [draftText]. It is only written with [glide], when the finger lifts.
     *
     * @param path everything the finger has passed. More can be added to the list later.
     */
    fun draw(path: List<PathPoint>, capitals: Capitals) {
        if (background == null || !glides || spacing == Spacing.NONE) return
        settle()
        val draft = draft ?: gapFor(capitals).let { Draft(it.before, it.capitals, missingCommas, corrects() && mends()) }.also { draft = it }
        draft.path = path
        readOn(draft)
    }

    private fun readOn(draft: Draft) {
        val engine = engine ?: return
        if (background == null || draft.isBeingRead || !draft.hasMore) return
        draft.isBeingRead = true
        val (path, last) = draft.path.toList() to draft.reading
        draft.pointsRead = path.size
        var found = last
        background.run({ if (this.draft === draft) found = draft.read(engine, last, path) }) {
            draft.isBeingRead = false
            if (this.draft === draft && !isWaiting) {
                draft.reading = found
                background.onDraft()
                readOn(draft)
            }
        }
    }

    /** What the stroke that is being drawn means so far, and how much of the start of that is certain. */
    val draftText: Pair<String, Int> get() = draft?.reading?.let { it.text to it.settledLength } ?: ("" to 0)

    /** Forgets the stroke that was being drawn, because it is none after all. */
    fun dropDraft() {
        if (draft == null || isWaiting) return
        draft = null
        background?.onDraft()
    }

    /** Whether a glide replaces [word]. At its end, or in the gap before it, the user wants to add another one. */
    private fun isReplacedByGlide(word: WordAtCursor) = when {
        word.right.isEmpty() || word.text.length > LONGEST_WORD -> false
        word.left.isEmpty() -> !word.before.endsWith(' ')
        else -> true
    }

    /** Types the first of [words], which were found for [path], into the [gap]. */
    private fun write(words: List<String>, path: List<PathPoint>, gap: Gap) {
        target.edit(Kind.TYPED, joins = word.isNotEmpty()) {
            val textBefore = makeRoom(gap)
            val shown = words.first()
            val revisions = add(RecentWord(shown, shown, separator = "", path = path), textBefore)
            rewrite(revisions, missing = shown.length)
            val text = mend(revisions.before + shown, ends = false, missing = shown.length)
            undos.clear() // backspace is for the new word now
            target.compose(shown)
            glided = Glided(words, text.dropLast(shown.length))
            if (gap.replaced != null) {
                mending = null
                reportFixed(gap.replaced.text, shown)
            } else {
                endMending(gap.before + shown, isSplit = false) // without new commas, which the user has not changed
            }
            remember(PastWord(shown, original = gap.replaced?.text, alternatives = words, isGlided = true))
            reporter?.onWord(isGlided = true)
            refresh()
        }
    }

    /**
     * Types all [words] of a stroke into the [gap] at once.
     *
     * @param alternatives what else the last one can mean
     */
    private fun writeAll(words: List<Draft.Word>, alternatives: List<String>, gap: Gap) {
        target.edit(Kind.TYPED, joins = word.isNotEmpty()) {
            val textBefore = makeRoom(gap)
            if (recentIn(textBefore).isEmpty()) recent.clear()
            val last = words.last()
            val finished = words.dropLast(1).joinToString("") { it.text + it.separator }
            // the engine has weighed them together already, so nothing changes until the next word is there
            for (word in words) {
                recent += RecentWord(word.text, word.text, if (word === last) "" else word.separator, path = word.path)
                val others = if (word === last) alternatives else emptyList()
                remember(PastWord(word.text, original = null, alternatives = (listOf(word.text) + others).distinct(), isGlided = true))
                reporter?.onWord(isGlided = true)
            }
            while (recent.size > MOST_RECENT) recent.removeFirst()
            target.commit(finished)
            val text = mend(textBefore + finished + last.text, ends = false, missing = last.text.length)
            undos.clear()
            target.compose(last.text)
            glided = Glided((listOf(last.text) + alternatives).distinct().take(SUGGESTIONS), text.dropLast(last.text.length))
            mending = null
            refresh()
        }
    }

    /**
     * Ends or removes what is where a glided word goes.
     *
     * @return the text before the new word after that
     */
    private fun makeRoom(gap: Gap): String {
        startKey()
        if (target.hasSelection()) startMending()
        startTyped()
        if (gap.replaced != null) {
            target.deleteBefore(gap.replaced.left.length)
            target.deleteAfter(gap.replaced.right.length)
        } else if (word.isNotEmpty() && gap.needsSpace) {
            return finishWord(" ").also { target.mark(kind = Kind.TYPED) }
        } else if (word.isNotEmpty()) {
            endWord()
        } else if (gap.needsSpace) {
            target.commit(" ")
            separate(" ")
            return addCommas(gap.before)
        }
        return gap.before
    }

    /**
     * Types a space, or turns the last one into a period if there were two quickly after each other.
     *
     * @param x where the space bar was hit, which can tell that a letter was meant
     */
    fun space(timeMs: Long, x: Float = Float.NaN, y: Float = Float.NaN) {
        settle()
        finishing(" ") { addSpace(Touch(x, y, timeMs, ' ')) }
    }

    private fun addSpace(touch: Touch) = target.edit(Kind.TYPED, joins = true) {
        val timeMs = touch.timeMs
        val lastMs = lastSpaceMs
        startKey()
        if (word.isNotEmpty()) {
            finishWord(" ")
            recent.lastOrNull()?.space = touch
            lastSpaceMs = timeMs
        } else {
            mending = null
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
                target.textNow(CONTEXT_LENGTH)?.let(::addCommas)
                target.commit(" ")
                separate(recent.lastOrNull()?.separator.orEmpty() + " ")
                lastSpaceMs = timeMs
            }
        }
        refresh()
    }

    fun newLine() {
        settle()
        finishing("\n", ::addLine)
    }

    private fun addLine() = target.edit(Kind.TYPED, joins = true) {
        startKey()
        if (word.isNotEmpty()) {
            finishWord("\n")
        } else {
            mending = null
            endSentence()
            target.textNow(CONTEXT_LENGTH)?.let(::addCommas)
            target.commit("\n")
        }
        recent.clear()
        refresh()
    }

    /**
     * Deletes the last character, or takes back a change that was made with the key before, see [TakesBack].
     *
     * @param isHeld whether the key is held, which only deletes
     */
    fun backspace(isHeld: Boolean = false) {
        settle()
        var isAtChange = false
        target.edit(Kind.DELETED, joins = true) { isAtChange = deleteLast(isHeld) }
        if (isAtChange && !isHeld) revisit() // offers what was typed, or what it was changed into
    }

    /** Returns whether the cursor is now right behind a word that was changed, or changed back. */
    private fun deleteLast(isHeld: Boolean): Boolean {
        broughtBack = emptyList() // they may be about to be deleted
        val undo = undos.lastOrNull()?.takeIf { it.isTakenBack(isHeld) }
        if (undo != null) undos.removeLast()
        val undoneBefore = undone.takeIf { undo != null }.orEmpty()
        undone = emptyList()
        if (word.isEmpty()) startMending()
        val others = undos.toList()
        val hadGlided = glided != null
        startKey(keepsGlided = hadGlided)
        var keepsRecent = word.isNotEmpty()
        var isAtChange = false
        if (hadGlided) {
            mending?.glided = glided?.words?.first()
            glided = null
            history.removeFirstOrNull()?.let { language?.takeBack(it.shown) }
            recent.removeLastOrNull()
            keepsRecent = true
            target.commit("")
        } else if (undo != null) {
            target.mark()
            target.deleteBefore(undo.written.length)
            target.commit(undo.original)
            val change = undo.change
            if (change != null) {
                insisted += change.past.shown.lowercase()
                remember(change.past)
                change.recent?.let { it.shown = it.typed }
                change.recent?.isDecided = true
                val words = change.correction?.words.orEmpty()
                // right behind the word, the next press may go on to delete it
                if (undo.isBare) broughtBack = words else words.forEach(::learn)
                undone = undoneBefore + listOfNotNull(change.correction)
            }
            mending = null // it is not about what Flickwort had written
            undo.commas.forEach { it.separator = it.separator.removePrefix(",") }
            undos += others
            keepsRecent = change == null || change.recent != null
            isAtChange = undo.isBare
        } else if (word.isNotEmpty()) {
            word.removeAt(word.lastIndex)
            target.compose(typedWord())
        } else if (target.hasSelection()) {
            target.commit("")
        } else {
            val length = lastCharacterLength(target.textBefore(LONGEST_CHARACTER))
            val left = others.lastOrNull { it.isLast && !it.isBare && isBefore(it.written) }?.bare()
            val mark = others.lastOrNull()?.takeIf { it.isMark && isBefore(it.written) }
            if (mark != null) unasked = target.textBefore(CONTEXT_LENGTH).dropLast(mark.written.length)
            if (length > 0) target.deleteBefore(length) else target.pressBackspace()
            if (left != null) undos += left
            isAtChange = left != null
        }
        if (!keepsRecent) recent.clear()
        refresh()
        return isAtChange
    }

    private fun isBefore(text: String) = target.textBefore(text.length) == text

    /** Whether backspace takes this back now. */
    private fun Undo.isTakenBack(isHeld: Boolean) = !isHeld && isBefore(written) && when (takesBack()) {
        TakesBack.FIRST_PRESS -> true
        TakesBack.SECOND_PRESS -> isBare || isMark // the mark is what was typed last, so that is no detour
        TakesBack.NEVER -> false
    }

    /** Replaces the word being typed, or the one that the cursor was put in, with one of [suggestions]. */
    fun pick(suggestion: String) {
        settle()
        questions.answer()
        target.edit(Kind.TYPED, joins = false) { write(suggestion) }
    }

    private fun write(suggestion: String) {
        val glided = glided
        val revisited = revisited
        val taken = undos.lastOrNull()?.takeIf { it.isBare }?.change?.correction
        val isRestored = undone.any { it.typed == revisited?.word && it.shown == suggestion } // as if nothing had happened
        if (revisited != null && suggestion != revisited.word) { // what was brought back was not right either
            broughtBack = emptyList()
            undone = emptyList()
        }
        startKey(keepsGlided = true)
        insisted += suggestion.lowercase()
        this.glided = null
        val typed = typedWord()
        val expansion = expansion()
        if (word.isEmpty() && glided == null) before = target.textBefore(CONTEXT_LENGTH) // it is one of the next words
        if (revisited == null) startTyped()
        if (revisited != null) {
            if (!isRestored) reportReplaced(revisited.word, suggestion)
            if (suggestion == taken?.typed) taken.words.forEach(::learn)
            mending = null
            target.deleteBefore(revisited.left)
            target.deleteAfter(revisited.word.length - revisited.left)
            target.commit(suggestion)
            recent.clear()
            remember(PastWord(suggestion, revisited.word, alternatives = revisited.alternatives.orEmpty()))
            return refresh()
        }
        val others = glided?.words.orEmpty()
        remember(PastWord(suggestion, glided?.words?.first() ?: typed.ifEmpty { null }, word.toList(), others))
        // who does not want a shortcut now says nothing about the word
        val refused = correction?.takeIf { suggestion == typed && expansion == null }
        if (refused != null) {
            learn(plainForm(typed, before))
            reporter?.onCorrection()
            reporter?.onUndone(typed, refused)
        }
        if (glided != null) {
            if (suggestion != glided.words.first()) reporter?.onFixed(glided.words.first(), suggestion, isGlided = true)
            recent.removeLastOrNull() // it is added again
            if (isOneWord(suggestion)) learn(plainForm(suggestion, glided.before))
        }
        if (glided == null) reporter?.onWord(isGlided = false)
        if (glided == null && suggestion != expansion) endMending(before + suggestion, isSplit = false)
        mending = null
        val separator = if (spacing == Spacing.SENTENCES) " " else ""
        val revisions = if (suggestion == expansion) {
            recent.clear() // see finishShortcut()
            Revisions(before, emptyList())
        } else {
            add(RecentWord(suggestion, suggestion, separator), glided?.before ?: before) // the user has decided
        }
        word.clear()
        if (spacing == Spacing.SENTENCES) {
            target.commit("$suggestion ")
            addedSpace = true
        } else {
            target.commit(suggestion)
            owesSpace = true
        }
        rewrite(revisions)
        addCommas(revisions.before + suggestion + separator)
        refresh()
    }

    /** Whether [suggestion] is a word that [hide] works for. What was typed is only offered to keep it. */
    fun canHide(suggestion: String): Boolean {
        val expansion = expansion() ?: revisited?.let { shortcuts(it.word) }
        return suggestion.none { it.isWhitespace() } && suggestion != typedWord() && suggestion != expansion
    }

    /** The user never wants to see [suggestion] again. The engine must know that already. */
    fun hide(suggestion: String) {
        settle()
        hidden += suggestion.lowercase()
        next = null
        show(suggestions) // the new ones may take a moment
        refresh()
    }

    /**
     * Makes [changes] anywhere in the text, which are in order and don't overlap. Their places are counted from the start of
     * the text field. The cursor stays where it is in the text, and one [undo] takes all of them back. Does nothing if the
     * app doesn't say where the cursor is.
     *
     * @param areFixes whether something was wrong before
     */
    fun fix(changes: List<TextChange>, areFixes: Boolean = true) {
        settle()
        startKey()
        endWord()
        mending = null
        typedFrom = null
        val cursor = target.cursorPosition()
        if (cursor != null) {
            // the last one first, so that the places of the others stay the same
            for ((index, change) in changes.reversed().withIndex()) {
                target.select(change.start, change.end)
                val old = target.selectedText()
                target.edit(Kind.CHANGED, joins = false, follows = index > 0) { target.commit(change.text) }
                if (areFixes && isOneWord(old) && isOneWord(change.text)) reportFixed(old, change.text)
            }
            val position = cursor + changes.filter { it.start < cursor }.sumOf { it.text.length - (minOf(it.end, cursor) - it.start) }
            target.select(position, position)
        }
        refresh()
    }

    /**
     * Takes back the last step: a word, a correction, or what was deleted in a row. Further calls take back the ones
     * before.
     */
    fun undo() {
        settle()
        broughtBack = emptyList() // the user only passed them on the way back
        undone = emptyList()
        startKey(noticesGlided = false)
        if (word.isNotEmpty()) mending = null // it is about to go again
        endWord()
        startMending()
        undone = target.undo().orEmpty()
        undone.mapTo(insisted) { it.typed.lowercase() }
        typedFrom = null
        broughtBack = undone.flatMap { it.words }
        lookAround()
        refresh()
    }

    /** Keeps the word being typed as it is and starts over, for example because the cursor was moved. */
    fun finish() {
        settle()
        startKey()
        // the cursor is somewhere else by now, but the last key has left this
        if (word.isEmpty()) endMending(latestText, isSplit = false, needsRest = true) else endWord()
        mending = null
        typedFrom = null
        study()
        target.check()
        refresh(showsNext = false) // the cursor may be anywhere by now, see [revisit]
    }

    /** The text field is gone, or it is another one by now. */
    fun leave() {
        questions.cancel()
        dropDraft()
        reportUndone()
        study()
    }

    /** Offers words for where the cursor is before anything was typed. */
    fun start() = refresh()

    /** Lets the learner see what was typed. The text field may have been emptied already. */
    private fun study() {
        if (unstudied.isEmpty() && word.isEmpty()) return
        if (offersNext() && ownEngine?.teaches != false) learner?.study(latestText, unstudied + listOf(typedWord()).filter { it.isNotEmpty() })
        unstudied.clear()
        next = null
    }

    /**
     * Goes on with the [engine] and the keys of another language, even in the middle of a word.
     *
     * @param letters its letter keys, which may be in other places than the ones that were tapped so far
     */
    fun switchTo(engine: SuggestionEngine?, letters: KeyboardLayout?) {
        settle()
        if (ownEngine?.teaches == false || engine?.teaches == false) study() // this only counts with the old one, or not at all
        ownEngine = engine
        next = null
        recent.clear() // their taps were on the old keys
        word.replaceAll { touch ->
            val key = letters?.keys?.find { it.letter?.toCapital() == touch.typed.toCapital() }
            if (key == null) touch else touch.copy(x = key.centerX, y = key.centerY)
        }
        refresh()
    }

    /** Goes on when the engine listens to other languages than before, on the same keys. */
    fun changeLanguages() {
        settle()
        next = null
        refresh()
    }

    /** Goes on with the same [letters] after they have moved, even in the middle of a word. */
    fun moveKeys(letters: KeyboardLayout) {
        history.replaceAll { PastWord(it.shown, it.original, alternatives = it.alternatives, isGlided = it.isGlided) } // without the old places
        switchTo(ownEngine, letters)
    }

    /** The user put the cursor somewhere. If that is in or at a finished word, offers what else it may be. */
    fun revisit() {
        settle()
        if (lookAround()) refresh()
    }

    /** Notices the finished word that the cursor is in or at, if there is one. Returns whether it makes sense to look. */
    private fun lookAround(): Boolean {
        if (!suggests || word.isNotEmpty() || glided != null || target.hasSelection()) return false
        val around = wordAtCursor()
        val (shown, before) = around.text to around.before
        if (shown.none { it.isLetter() } || shown.any { it.isDigit() } || shown.length > LONGEST_WORD || isAttached(before)) return true
        val past = history.find { it.shown == shown }
        val touches = past?.touches?.ifEmpty { null } ?: tapsFor(shown)
        val known = listOfNotNull(shortcuts(shown), past?.original) + past?.alternatives.orEmpty()
        revisited = Revisited(shown, around.left.length, touches, before, known)
        return true
    }

    /** Finds the word that the cursor is in or at. It is empty if there is none, and too long if it may go on. */
    private fun wordAtCursor(): WordAtCursor {
        val text = target.textBefore(CONTEXT_LENGTH)
        val left = text.takeLastWhile(Mending::isInWord).trimStart('\'', '’')
        val right = target.textAfter(LONGEST_WORD + 1).takeWhile(Mending::isInWord).trimEnd('\'', '’')
        return WordAtCursor(text.dropLast(left.length), left, right)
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
     *
     * @param selects whether to select the text that the cursor passes. Apps that don't say where the cursor is only get
     *   it moved.
     */
    fun startSlide(deletes: Boolean = false, selects: Boolean = false): Boolean {
        settle()
        startKey()
        endWord()
        typedFrom = null
        if (!deletes) mending = null
        target.check()
        refresh(showsNext = false) // what is slid over is not studied yet, because it may be deleted
        val position = target.cursorPosition()
        if (selects && position != null) {
            slide = selectingSlide(position)
            return true
        }
        if (position != null && target.hasSelection()) target.select(position, position)
        val before = target.textBefore(SLIDE_LENGTH)
        if (position == null && deletes && (before.isEmpty() || target.hasSelection())) return false
        slide = Slide(deletes, position, before, target.textAfter(SLIDE_LENGTH))
        return true
    }

    /** A slide that selects text, or goes on with what is selected already. [end] is the cursor or the end of that. */
    private fun selectingSlide(end: Int): Slide {
        val selected = target.selection()
        val start = end - selected.length
        val (before, after) = target.textBefore(SLIDE_LENGTH) to target.textAfter(SLIDE_LENGTH)
        val goesBackwards = selection == Selection(start, end, backwards = true)
        return if (goesBackwards) {
            Slide(false, start, before, selected + after, anchor = end)
        } else {
            Slide(false, end, before + selected, after, anchor = start)
        }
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
        select(slide, slide.position + change)
    }

    /** Puts the cursor of a [slide] at [position]. */
    private fun select(slide: Slide, position: Int) {
        val anchor = slide.anchor ?: position
        target.select(minOf(anchor, position), maxOf(anchor, position))
        selection = Selection(minOf(anchor, position), maxOf(anchor, position), backwards = position < anchor)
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
            if (ended.position != null) lookAround()
            return refresh()
        }
        // selected again, because a late report from the app can say that nothing is
        if (ended.position != null) target.select(ended.position - length, ended.position)
        target.edit(Kind.DELETED, joins = false) {
            startMending()
            if (ended.position != null) target.commit("") else target.deleteBefore(length)
            refresh()
        }
    }

    /** Puts everything back to where it was when the slide began. */
    fun cancelSlide() {
        slide?.let { if (it.position != null) select(it, it.position) }
        slide = null
    }

    /** The text around the cursor, which begins at [offset] in the whole text, and what is [selected] in it. */
    private class Surroundings(val text: String, val offset: Int, val selected: Span)

    /** Finishes what is being typed and looks at the text. Null if the app doesn't say what is there. */
    private fun look(): Surroundings? {
        finish()
        val selected = target.selection()
        if (target.hasSelection() && selected.isEmpty()) return null
        val position = target.cursorPosition() ?: return null
        val before = target.textBefore(SURROUNDINGS)
        val start = position - selected.length
        return Surroundings(before + selected + target.textAfter(SURROUNDINGS), start - before.length, Span(before.length, before.length + selected.length))
    }

    /**
     * Selects the word at the cursor, or more if something is selected already: its sentence, its paragraph, and then all.
     * Returns false if there is no more, or if the app doesn't say what is in the text.
     */
    fun selectMore(): Boolean {
        val around = look() ?: return false
        val wider = Selecting.widen(around.text, around.selected) ?: return false
        select(around.offset + wider.start, around.offset + wider.end)
        return true
    }

    /** Selects from [start] to [end], or only puts the cursor there. Which end moves on is open until the next move. */
    private fun select(start: Int, end: Int) {
        target.select(start, end)
        selection = null
        lookAround()
        refresh()
    }

    /**
     * Moves the cursor by a character, a word or a line, or to an end of the text.
     *
     * If something is selected, that grows or shrinks instead. The end that lies in the direction of the first move is the
     * one that moves from then on.
     *
     * @param selects whether to begin a selection if there is none
     */
    fun move(move: Move, selects: Boolean = false) {
        val around = look() ?: return moveWithArrows(move)
        val (start, end) = around.selected.let { it.start + around.offset to it.end + around.offset }
        val movesStart = !around.selected.isEmpty && (selection?.takeIf { it.start == start && it.end == end }?.backwards ?: move.isBack)
        val from = if (movesStart) around.selected.start else around.selected.end
        val to = around.offset + when (move) {
            Move.PREVIOUS_CHARACTER -> from - lengthOfLast(1, around.text.substring(0, from).takeLast(LONGEST_CHARACTER))
            Move.NEXT_CHARACTER -> from + lengthOfFirst(1, around.text.drop(from).take(LONGEST_CHARACTER))
            Move.LINE_UP, Move.LINE_DOWN -> {
                // at an end of the text, an arrow key could lead out of the text field
                if (from == if (move.isBack) 0 else around.text.length) return
                if (around.selected.isEmpty && !selects) return target.pressArrow(move.arrow)
                otherLine(from + around.offset, move.arrow) - around.offset
            }
            Move.PREVIOUS_WORD -> Selecting.wordBefore(around.text, from)
            Move.NEXT_WORD -> Selecting.wordAfter(around.text, from)
            Move.START -> 0
            Move.END -> around.text.length
        }
        if (around.selected.isEmpty && !selects) return select(to, to)
        val anchor = if (movesStart) end else start
        select(minOf(anchor, to), maxOf(anchor, to))
        if (anchor != to) selection = Selection(minOf(anchor, to), maxOf(anchor, to), backwards = to < anchor)
    }

    /**
     * Returns where [arrow] leads from the place [from]. Only the app knows where its lines end, so this puts the cursor
     * there and presses the key.
     */
    private fun otherLine(from: Int, arrow: Arrow): Int {
        target.select(from, from)
        target.pressArrow(arrow)
        // the app can get to the first question before it gets to the key
        return target.cursorPosition()?.takeIf { it != from } ?: target.cursorPosition() ?: from
    }

    private val Move.arrow
        get() = when (this) {
            Move.PREVIOUS_CHARACTER, Move.PREVIOUS_WORD -> Arrow.LEFT
            Move.NEXT_CHARACTER, Move.NEXT_WORD -> Arrow.RIGHT
            Move.LINE_UP -> Arrow.UP
            Move.LINE_DOWN -> Arrow.DOWN
            Move.START -> Arrow.HOME
            Move.END -> Arrow.END
        }

    /** For apps that don't say where the cursor is. Those also don't say how far it is to the ends of the text. */
    private fun moveWithArrows(move: Move) {
        if (target.hasSelection()) return
        when (move) {
            Move.PREVIOUS_WORD -> target.pressArrows(-lengthOfLastWords(1, target.textBefore(SLIDE_LENGTH)))
            Move.NEXT_WORD -> target.pressArrows(target.textAfter(SLIDE_LENGTH).let { Selecting.wordAfter(it, 0) })
            else -> target.pressArrow(move.arrow)
        }
    }

    /** Puts the cursor behind what is selected. */
    fun unselect() {
        finish()
        val end = target.cursorPosition() ?: return
        if (target.hasSelection()) select(end, end)
    }

    /** Deletes what is selected. [undo] brings it back. */
    fun deleteSelection() {
        finish()
        if (target.hasSelection()) backspace()
    }

    /**
     * Forgets what only the next key may depend on.
     *
     * @param keepsGlided whether the glided word can still be replaced. If not, it is finished.
     * @param noticesGlided whether the user has left the glided word as it is
     */
    private fun startKey(keepsGlided: Boolean = false, noticesGlided: Boolean = true) {
        val finished = glided
        if (finished != null && !keepsGlided) {
            // first, because Flickwort's own text fields report the cursor before this returns, which can lead back here
            glided = null
            target.finishComposing()
            if (noticesGlided) notice(finished)
        }
        broughtBack.forEach(::learn)
        broughtBack = emptyList()
        reportUndone()
        revisited = null
        addedSpace = false
        owesSpace = false
        lastSpaceMs = NEVER
        undos.clear()
    }

    /**
     * Ends the word being typed, if there is one, without changing it.
     *
     * @param isSplit whether something comes between it and what is behind the cursor
     */
    private fun endWord(isSplit: Boolean = false) {
        recent.clear()
        if (word.isEmpty()) return
        unstudied += typedWord()
        reporter?.onWord(isGlided = false)
        endMending(before + typedWord(), isSplit)
        word.clear()
        target.finishComposing()
    }

    /**
     * Ends the word being typed with [separator], and corrects it and the ones before if that is called for.
     *
     * @return the text before the cursor after that
     */
    private fun finishWord(separator: String): String {
        ownExpansion()?.let { return finishShortcut(it, separator) }
        val touches = word.toList()
        val joined = engine?.takeIf { corrects() }?.let { doubtfulIn(before)?.rejoin(it, touches) }
        if (joined != null) return finishRejoined(joined, separator)
        questions.answer()
        val typed = typedWord()
        val shown = correction ?: typed
        val plain = plainForm(typed, before)
        val finished = finished(typed, shown, separator, touches, before)
        reporter?.onWord(isGlided = false)
        endMending(before + shown, isSplit = true)
        val revisions = add(finished, before)
        word.clear()
        remember(PastWord(shown, typed.takeIf { it != shown }, touches))
        if (shown != typed) {
            val correction = Correction(typed, shown, listOf(plain))
            reporter?.onCorrection()
            target.mark(separator, corrected = listOf(correction))
            target.commit(shown + separator)
            undos += Undo(shown + separator, typed + separator, Change(correction, PastWord(typed, shown, touches), finished), isLast = true)
        } else {
            target.finishComposing()
            target.commit(separator)
            if (!isAttached(before) && engine?.let { isNew(it, typed, before) } == true) {
                learner?.notice(plain)
                finished.noticed = plain
            }
        }
        return endWith(finished, revisions)
    }

    /**
     * Goes over the sentence now that [last] is in the text, which has led to [revisions].
     *
     * @return the text before the cursor after that
     */
    private fun endWith(last: RecentWord, revisions: Revisions): String {
        val separator = last.separator
        rewrite(revisions)
        val text = addCommas(mend(revisions.before + last.shown + separator, endsJudged(separator)))
        separate(separator)
        return text
    }

    /** What the user has set for the word being typed, if that is a shortcut. */
    private fun expansion() = if (!suggests || word.isEmpty() || isAttached(before)) null else shortcuts(typedWord())

    /** The same if it takes the place of the word by itself. */
    private fun ownExpansion() = if (expands()) expansion() else null

    /**
     * Puts [text] in place of the shortcut being typed, and [separator] behind it.
     *
     * @return the text before the cursor after that
     */
    private fun finishShortcut(text: String, separator: String): String {
        val typed = typedWord()
        questions.drop()
        reporter?.onWord(isGlided = false)
        mending = null
        word.clear()
        recent.clear() // the engine can't judge words together with a whole text
        typedFrom = null // and that is just as the user wants it
        remember(PastWord(text, typed))
        target.mark(separator)
        target.commit(text + separator)
        undos += Undo(text + separator, typed + separator, Change(correction = null, PastWord(typed, text), recent = null), isLast = true)
        return before + text + separator
    }

    private fun finished(typed: String, shown: String, separator: String, touches: List<Touch>, before: String) =
        RecentWord(typed, shown, separator, if (isAttached(before) || isShortened(typed, before)) emptyList() else touches)

    /** The [recent] words if they are still at the end of the text [before]. If not, something else has changed it. */
    private fun recentIn(before: String): List<RecentWord> = if (before.endsWith(textOf(recent))) recent.toList() else emptyList()

    /** The word that ends the text [before], if the space behind it may be a slip. */
    private fun doubtfulIn(before: String): Doubtful? {
        val first = recentIn(before).lastOrNull()?.takeIf { !it.isDecided } ?: return null
        val space = first.space ?: return null
        return Doubtful(first.touches, space, before.dropLast(first.shown.length + first.separator.length))
    }

    /** The words of [text], which replaces two words and is followed by [separator]. */
    private fun rejoinedWords(text: String, separator: String): List<RecentWord> {
        val words = text.split(' ')
        return words.mapIndexed { index, word -> RecentWord(word, word, if (index < words.lastIndex) " " else separator) }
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
        val correction = Correction(old, text, typed)
        reporter?.onWord(isGlided = false)
        reporter?.onCorrection()
        mending = null
        first.noticed?.let { learner?.unnotice(it) }
        word.clear()
        target.finishComposing()
        target.mark(separator, corrected = listOf(correction))
        target.deleteBefore(old.length)
        target.commit(text + separator)
        undos += Undo(text + separator, old + separator, Change(correction, PastWord(second, null), recent = null), isLast = true)

        val words = rejoinedWords(text, separator)
        words.dropLast(1).forEach { word ->
            remember(PastWord(word.shown, first.shown))
            recent += word
        }
        val last = words.last()
        remember(PastWord(last.shown, if (words.size == 1) old else second))
        return endWith(last, add(last, start + text.dropLast(last.shown.length)))
    }

    /**
     * Adds [word] to the [recent] ones and judges those again, now that it follows them. The text field still has to be
     * changed after this, see [rewrite].
     *
     * @param before the text before the word
     */
    private fun add(word: RecentWord, before: String): Revisions {
        if (recentIn(before).isEmpty()) recent.clear()
        val start = before.removeSuffix(textOf(recent))
        recent += word
        val ends = endsJudged(word.separator)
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
            val corrected = revisions.all.filter { it.word.shown != it.word.typed }.map(::correctionOf)
            target.mark(changed.last().shown.takeLast(missing), corrected = corrected)
            val longer = revisions.all.sumOf { it.word.shown.length - it.old.length }
            target.deleteBefore(text.length - longer - missing)
            target.commit(text.dropLast(missing))
        }
        for (revision in revisions.all) {
            val word = revision.word
            if (word.shown != word.typed) {
                // it was a mistake, so it is not one of the user's words
                word.noticed?.let { learner?.unnotice(it) }
                word.noticed = null
            }
            remember(PastWord(word.shown, word.typed.takeIf { it != word.shown }, word.touches))
            // if this already brought back what was typed, there is nothing to undo
            if (word.shown == word.typed) continue
            // when this one is undone, the ones before it have been, and the ones behind it have not
            val rest = textOf(recent.dropWhile { it !== word }).removePrefix(word.shown)
            val past = PastWord(word.typed, word.shown, word.touches)
            undos += Undo(word.shown + rest, word.typed + rest, Change(correctionOf(revision), past, word), isLast = word === recent.last())
            if (revision.old == word.typed) reporter?.onCorrection() // otherwise it was one before
        }
        while (recent.size > MOST_RECENT) recent.removeFirst()
    }

    private fun correctionOf(revision: Revision) = revision.word.let {
        Correction(it.typed, it.shown, listOf(plainForm(it.typed, revision.before)))
    }

    /**
     * Remembers the text before the user changes it by hand, unless they have begun already.
     *
     * @param isTyping whether they type a letter, which only changes a word if the cursor is at one or if it is selected
     */
    private fun startMending(isTyping: Boolean = false) {
        if (reporter == null || mending != null) return
        val selected = target.selection()
        val text = target.textBefore(Mending.WINDOW)
        val rest = target.textAfter(LONGEST_WORD + 1).takeWhile(Mending::isInWord)
        val isAtWord = rest.isNotEmpty() || text.lastOrNull()?.let(Mending::isInWord) == true
        if (!isTyping || isAtWord || selected.isNotEmpty()) mending = Mending((text + selected).takeLast(Mending.WINDOW), rest)
    }

    /**
     * Reports what the user has changed since [startMending].
     *
     * @param text what is before the cursor now
     * @param isSplit whether something was typed between that and what is behind the cursor
     * @param needsRest whether it only counts if the cursor was inside the word. Behind it, the user may only have
     *   deleted something.
     */
    private fun endMending(text: String, isSplit: Boolean, needsRest: Boolean = false) {
        val ended = mending ?: return
        mending = null
        if (needsRest && !ended.isInside) return
        val fix = ended.compare(text, isSplit) ?: return
        if (isAttached(text.dropLastWhile(Mending::isInWord))) return
        val isGlided = fix.old == ended.glided || isGlided(fix.old)
        if (fix.isLikely || fix.isLast && isGlided) reporter?.onFixed(fix.old, fix.new, isGlided)
    }

    /** Reports that the user has replaced [old] with [new], which may be what they had typed at first. */
    private fun reportReplaced(old: String, new: String) {
        if (shortcuts(old) == new || shortcuts(new) == old) return // these can be private, and are never wrong
        val past = history.find { it.shown == old }
        if (past?.original == new && !past.isGlided && past.touches.isNotEmpty()) reporter?.onUndone(new, old) else reportFixed(old, new)
    }

    private fun reportFixed(old: String, new: String) {
        if (old != new) reporter?.onFixed(old, new, isGlided(old))
    }

    /** Whether [word] is one that Flickwort has made of a glide. */
    private fun isGlided(word: String) = history.find { it.shown == word }?.isGlided == true

    /** The user went on after they took back a correction, so it was wrong. */
    private fun reportUndone() {
        undone.forEach { reporter?.onUndone(it.typed, it.shown) }
        undone = emptyList()
    }

    /** The user begins to type at the cursor, or in place of what is selected. */
    private fun startTyped() {
        val start = target.expectedPosition()?.minus(target.selection().length)
        typedFrom = if (start == null) null else minOf(typedFrom ?: start, start)
    }

    /**
     * Changes what is certainly wrong in the last sentence of [text], which is before the cursor, as far as the user has just
     * typed it. This sees much more of the sentence than [judge], but knows nothing about where the keys were hit.
     *
     * @param ends whether the sentence ends there
     * @param missing how many characters at the end are not in the text field yet
     * @return the text after that
     */
    private fun mend(text: String, ends: Boolean, missing: Int = 0): String {
        val engine = engine?.takeIf { corrects() && mends() } ?: return text
        val sentence = text.dropLastWhile { it in ENDS_SENTENCE || it == ' ' }.indexOfLast { it in ENDS_SENTENCE } + 1
        if (text.substring(sentence).trim().none { it == ' ' }) { // it is a new one
            mended.clear()
            insisted.clear()
        }
        val found = engine.mend(text, ends)
        val typed = target.expectedPosition()?.minus(typedFrom ?: return text) ?: return text
        val there = text.length - missing
        val changes = found.filter {
            val old = text.substring(it.start, it.end)
            // the first word can be cut off
            it.start >= maxOf(there - typed, sentence, if (text.length >= CONTEXT_LENGTH) 1 else 0) && it.end <= there &&
                old.trim().lowercase() !in insisted && mended.add(text.substring(sentence, it.start).takeLast(COMMA_CONTEXT) + old)
        }
        if (changes.isEmpty()) return text
        followMended(text, changes)
        val start = changes.first().start
        val result = StringBuilder(text)
        val corrections = changes.map { Correction(text.substring(it.start, it.end), it.text, emptyList()) }
        val undos = ArrayList<Undo>()
        for ((change, correction) in changes.zip(corrections).reversed()) {
            // when this one is undone, the ones before it have been, and the ones behind it have not
            val rest = result.substring(change.end)
            result.replace(change.start, change.end, change.text)
            val past = PastWord(correction.typed.trim(), change.text)
            undos += Undo(change.text + rest, correction.typed + rest, Change(correction, past, recent = null))
            remember(PastWord(change.text, past.shown))
            reporter?.onCorrection()
        }
        this.undos += undos
        target.mark(text.takeLast(missing), corrected = corrections)
        target.deleteBefore(there - start)
        target.commit(result.substring(start, result.length - missing))
        if (missing == 0) target.mark(kind = Kind.TYPED) // the user may have typed something else with this key
        return result.toString()
    }

    /** Puts the [changes] to [text] into the [recent] words, which end it. */
    private fun followMended(text: String, changes: List<TextChange>) {
        var start = text.length - textOf(recent).length
        val words = HashMap<Int, RecentWord>()
        for (word in recent) {
            words[start] = word
            start += word.shown.length + word.separator.length
        }
        val oldest = words.keys.minOrNull() ?: return
        for (change in changes.filter { it.end > oldest }) {
            val word = words[change.start]?.takeIf { change.end - change.start == it.shown.length } ?: return recent.clear()
            word.noticed?.let { learner?.unnotice(it) }
            word.noticed = null
            word.shown = change.text
            word.isDecided = true // the taps would say what it was before
        }
    }

    /**
     * Adds the commas that are certainly missing before the [recent] words, which end the [text] before the cursor. All
     * of them must be finished.
     *
     * @return the text after that
     */
    private fun addCommas(text: String): String {
        val latest = textOf(recent)
        if (recent.isEmpty() || !text.endsWith(latest)) return text
        val finished = text.dropLast(recent.last().separator.length)
        val sentence = finished.indexOfLast { it in ENDS_SENTENCE } + 1
        if (finished.substring(sentence).trimStart().none { it == ' ' }) addedCommas.clear() // it is a new one
        // the word before each place, or null if it is not one of the recent ones
        val places = HashMap<Int, RecentWord?>()
        var start = text.length - latest.length
        recent.forEachIndexed { index, word ->
            places[start - 1] = recent.getOrNull(index - 1)
            start += word.shown.length + word.separator.length
        }
        val missing = missingCommas(finished).filter {
            it in places && addedCommas.add(finished.substring(sentence, it).replace(",", "").takeLast(COMMA_CONTEXT))
        }
        if (missing.isEmpty()) return text
        val original = text.substring(missing.first())
        val written = StringBuilder(original)
        for (place in missing.reversed()) written.insert(place - missing.first(), ',')
        target.mark()
        target.deleteBefore(original.length)
        target.commit(written.toString())
        target.mark(kind = Kind.TYPED) // the user may have typed something else with this key
        val words = missing.mapNotNull { places[it] }
        for (word in words) {
            word.separator = "," + word.separator
            word.space = null // so it is no slip
        }
        undos += Undo(written.toString(), original, change = null, commas = words)
        return text.dropLast(original.length) + written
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
        if (engine?.knows(word) != true) {
            hidden -= word.lowercase()
            learner?.learn(word)
        }
    }

    /** The user has left the [glided] word as it is. If no list has it, it was made of two others, like "changelog". */
    private fun notice(glided: Glided) {
        val word = glided.words.first()
        if (isOneWord(word) && engine?.knows(word) == false) learner?.notice(plainForm(word, glided.before))
    }

    private fun remember(past: PastWord) {
        if (past.shown == past.original) return remember(PastWord(past.shown, null, past.touches, past.alternatives))
        if (past.shown.none { it.isWhitespace() }) {
            unstudied += past.shown
            language?.write(past.shown, past.original)
        }
        history.addFirst(past)
        if (history.size > MOST_HISTORY) history.removeLast()
    }

    private fun typedWord() = word.joinToString("") { it.typed.toString() }

    /** @param showsNext whether to offer the next words if there is nothing else */
    private fun refresh(showsNext: Boolean = true) {
        questions.drop()
        if (target.isEditing) target.textNow(STUDIED_LENGTH)?.let { latestText = it }
        val engine = engine?.takeIf { word.isNotEmpty() } ?: return refreshBetweenWords(showsNext)
        // until there is an answer, the old suggestions stay, so that nothing flickers
        val (typed, touches, before) = Triple(typedWord(), word.toList(), before)
        questions.ask({ engine.suggest(touches, before, SUGGESTIONS) }) { found ->
            val new = ownExpansion() ?: correctionIn(found, before).takeIf { corrects() }
            correction = new
            suggestions = (listOfNotNull(new ?: expansion(), typed.takeIf { new != null }) + found.words).distinct().take(SUGGESTIONS)
        }
    }

    private fun refreshBetweenWords(showsNext: Boolean) {
        correction = null
        if (unstudied.size >= MOST_UNSTUDIED) study()
        val revisited = revisited
        when {
            glided != null -> show(glided?.words.orEmpty())
            revisited != null -> offerAlternatives(revisited)
            showsNext -> offerNext()
            else -> show(emptyList())
        }
    }

    private fun offerAlternatives(revisited: Revisited) {
        revisited.alternatives?.let { return show(it) }
        val engine = engine
        val find = { engine?.suggest(revisited.touches, revisited.before, SUGGESTIONS + 1)?.words.orEmpty() }
        questions.ask(find) { found ->
            val all = ((revisited.known + found).distinct() - revisited.word).take(SUGGESTIONS)
            revisited.alternatives = all
            show(all)
        }
    }

    /** Offers the words that may come after the text before the cursor, if a new one can start there. */
    private fun offerNext() {
        val engine = engine
        if (engine == null || !suggests || !offersNext() || target.hasSelection()) return show(emptyList())
        val text = target.textNow(CONTEXT_LENGTH) ?: return show(emptyList())
        if (text.lastOrNull()?.isWhitespace() == false) return show(emptyList())
        next?.let { if (it.before == text) return show(it.words) }
        val capitals = if (wantsCapital(text)) Capitals.FIRST else Capitals.NONE
        questions.ask({ engine.next(text, capitals, SUGGESTIONS) }) { words ->
            next = Next(text, words)
            show(words)
        }
    }

    private fun show(words: List<String>) {
        suggestions = words.filter { it.lowercase() !in hidden }
    }

    companion object {
        const val SUGGESTIONS = 3
        private const val NEVER = Long.MIN_VALUE
        private const val DOUBLE_SPACE_MS = 700
        private const val CONTEXT_LENGTH = 200
        private const val LONGEST_CHARACTER = 64
        private const val LONGEST_WORD = 40
        private const val MOST_HISTORY = 100

        /** How much of the text before a comma tells which one it is. */
        private const val COMMA_CONTEXT = 40

        /** How much text to study, and after how many words at the latest. They have to fit into that text. */
        private const val STUDIED_LENGTH = 400
        private const val MOST_UNSTUDIED = 40

        /** How many words to judge again when the next one is there. The engine looks at three at a time. */
        private const val MOST_RECENT = 4

        /** What can be between words that belong together, apart from a space. */
        private val JOINS_WORDS = setOf("", ",")

        /** How far one slide can go. */
        private const val SLIDE_LENGTH = 2000

        /** How much text to look at on each side to select or pass a part of it. More takes long to come from the app. */
        private const val SURROUNDINGS = 20_000
        private const val CLOSES_WORD = ".,!?;:)"
        private const val FINISHES_WORD = "$CLOSES_WORD\"”»"
        private const val BEFORE_WORD = "\"“”„«'‘([{¿¡*~…!?,;:—–"

        /** Follows characters that are also shown as text otherwise, such as a heart. */
        private const val EMOJI_STYLE = '\uFE0F'

        /** Follows a number to put it on a key. */
        private const val KEYCAP = '\u20E3'

        private const val ENDS_SENTENCE = ".!?…:\n"

        /** What ends a sentence for sure, so that its last word is judged again. */
        private const val ENDS_JUDGED = ".!?…\n"

        private fun isOneWord(text: String) = text.none { it.isWhitespace() }

        private fun endsJudged(separator: String) = separator.firstOrNull()?.let { it in ENDS_JUDGED } == true

        /** Whether [word] is worth learning, unless it is not a word. [before] is the text before it. */
        private fun isNew(engine: SuggestionEngine, word: String, before: String) =
            !engine.knows(word) && !engine.isSlip(word, before)

        /** The correction that was [found] for a word after [before], if words can be corrected there. */
        private fun correctionIn(found: Suggestions, before: String) = found.correction.takeIf { !isAttached(before) }

        /** Whether a word after [before] is part of something longer, like a web address or a hashtag. */
        private fun isAttached(before: String) =
            before.isNotEmpty() && !before.last().isWhitespace() && before.last() !in BEFORE_WORD && !endsWithEmoji(before)

        /** Whether [typed] is all that is left of a word behind an apostrophe, as in "'n" or "'t". The engine knows nothing of that. */
        private fun isShortened(typed: String, before: String) = typed.length == 1 && startsWithApostrophe(before)

        /** Whether the last character of [text] is an emoji, or another one that is not for writing words. */
        private fun endsWithEmoji(text: String): Boolean {
            if (text.isEmpty()) return false
            val last = text.codePointBefore(text.length)
            return last == EMOJI_STYLE.code || last == KEYCAP.code || last > 0xFFFF && !Character.isLetterOrDigit(last)
        }

        /** Returns how [typed] is to be remembered: without capitals that say nothing about the word itself. */
        private fun plainForm(typed: String, before: String): String {
            val sentence = (beforeArticle(before) ?: before).trimEnd(' ', '"', '“', '„', '«', '(', '\'', '¿', '¡')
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
                else -> last in "$CLOSES_WORD”»…%’"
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
