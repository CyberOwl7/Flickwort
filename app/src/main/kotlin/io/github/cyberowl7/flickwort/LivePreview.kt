// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import android.content.Context
import android.os.Handler
import android.os.Looper
import io.github.cyberowl7.flickwort.typing.DoneText
import io.github.cyberowl7.flickwort.typing.Language
import io.github.cyberowl7.flickwort.typing.Speech
import java.util.concurrent.atomic.AtomicBoolean

/**
 * What a text is turned into: the language with the ISO 639 code [language], or English the way that all of [speeches] talk
 * together. Only one of both is there.
 */
data class PreviewChoice(val language: String?, val speeches: Set<Speech> = emptySet()) {
    val speech: Speech? get() = Speech.of(speeches)

    /** With [speech] as well, or without it if it is there already. The last one stays. */
    fun toggle(speech: Speech) =
        PreviewChoice(null, if (speech in speeches) (speeches - speech).ifEmpty { speeches } else speeches + speech)

    override fun toString() = language ?: speeches.joinToString(",") { it.name }

    companion object {
        /** Reads what [toString] has written. */
        fun of(text: String): PreviewChoice {
            val speeches = text.split(',').mapNotNull { name -> Speech.entries.find { it.name == name } }.toSet()
            return PreviewChoice(text.takeIf { speeches.isEmpty() && it.isNotEmpty() }, speeches)
        }
    }
}

/** Says [text] in another way, see [PreviewChoice]. Returns null if that was [cancelled]. */
internal fun turnInto(choice: PreviewChoice, service: TranslationService, text: String, cancelled: AtomicBoolean): TranslationState.Done? {
    val source = service.languageOf(text.trim())
    val speech = choice.speech
    val to = if (speech == null) choice.language ?: return null else PhoneTranslator.ENGLISH
    val translated = if (source == to) {
        TranslationState.Done(Translation(text, source), to)
    } else {
        try {
            translateInto(listOf(to), service, text, source, cancelled)
        } catch (error: TranslationException) {
            // words that are not English are fun as well
            if (speech == null || error.problem != TranslationProblem.MISSING) throw error
            TranslationState.Done(Translation(text, source.orEmpty()), to)
        } ?: return null
    }
    if (speech == null) return translated
    return translated.copy(translation = translated.translation.let { it.copy(text = speech.say(it.text)) })
}

/**
 * Shows what the text field will say in another language or another way of talking while the user types normally. Only for
 * the main thread.
 *
 * @param typed the languages that the user types in
 * @param read reads the text field
 */
class LivePreview(
    context: Context,
    private val preferences: Preferences,
    spoken: () -> Language?,
    typed: () -> List<Language>,
    private val read: () -> WholeText?,
    private val onChange: () -> Unit,
) {
    /** The [text] that is turned into something else, and where it starts in [whole]. */
    class Part(val whole: WholeText, val start: Int, val isSelected: Boolean) {
        val text = if (isSelected) whole.text.substring(start, whole.cursor) else whole.text.substring(start)
        val end get() = start + text.length
    }

    private val translator = TextTranslator(context, preferences, spoken, typed, ::onState)
    private val done = DoneText()
    private val mainThread = Handler(Looper.getMainLooper())
    private val update = Runnable { update() }
    private var isStarted = false

    /** Null if the app doesn't say what is in the text field. */
    var part: Part? = null
        private set

    /** What [result] was made of. */
    private var shown: Pair<String, PreviewChoice>? = null

    /** The last result. It can be for a text that has changed since. */
    var result: TranslationState.Done? = null
        private set

    var problem: TranslationProblem? = null
        private set

    /** Whether the text only goes to the user's service after a tap. */
    var waits = false
        private set

    /** Whether the result is to go into the text field as soon as it is there. */
    var isWanted = false

    var choice = preferences.previewChoice ?: first()
        set(value) {
            if (value == field) return
            field = value
            preferences.previewChoice = value
            if (isStarted) turnAgain()
        }

    /** The ones that come first for someone who has never chosen. */
    private fun first(): PreviewChoice {
        val languages = targets
        val language = preferences.recentTargets.find { it in languages } ?: languages.find { it != preferences.language.base.code }
        return if (language == null) PreviewChoice(null, setOf(Speech.UWU)) else PreviewChoice(language)
    }

    /** What the user can translate into, as ISO 639 codes. */
    val targets: List<String> get() = translator.chosenTargets

    /** Who translates, if that is someone else than the phone. */
    val online: String? get() = translator.service.takeIf { it !is PhoneTranslator && choice.speech == null }?.title

    val serviceTitle: String get() = translator.service.title

    /** Whether [result] is what the text field says now. */
    val isCurrent get() = result != null && shown == part?.text?.let { it to choice }

    val isEmpty get() = part?.text?.isBlank() == true

    /** The text may have changed. Looks at it once the user pauses, which takes longer for a translation. */
    fun follow() {
        isStarted = true
        mainThread.removeCallbacks(update)
        mainThread.postDelayed(update, if (choice.speech != null) SHORT_PAUSE_MS else PAUSE_MS)
    }

    /** Looks at the text right now. */
    fun update() {
        isStarted = true
        mainThread.removeCallbacks(update)
        val old = part?.text
        part = readPart()
        if (part?.text == old && (isCurrent || problem != null || waits || translator.isRunning)) return
        turn(isAsked = false)
    }

    private fun readPart(): Part? {
        val whole = read() ?: return null
        val start = done.follow(whole.text)
        return if (whole.selected > 0) Part(whole, whole.cursor - whole.selected, isSelected = true) else Part(whole, start, isSelected = false)
    }

    /** @param isAsked whether the user has tapped something for this, so that the text may go to their service */
    private fun turn(isAsked: Boolean) {
        translator.cancel()
        problem = null
        waits = false
        val text = part?.text
        if (text.isNullOrBlank()) {
            result = null
            isWanted = false
        } else if (online != null && !isAsked && !preferences.previewsOnline) {
            waits = true
            result = null
        } else {
            return translator.turn(text, choice)
        }
        onChange()
    }

    /** Does it again, for example after the user has chosen something else. If all of the text is done, it starts over. */
    private fun turnAgain(isAsked: Boolean = false) {
        part = readPart()
        if (isEmpty) startOver()
        turn(isAsked)
    }

    private fun startOver() {
        done.reset()
        part = readPart()
    }

    /** The user has tapped on what is there instead of a result. */
    fun ask() = turnAgain(isAsked = true)

    /** Turns the text into something else and puts it into the text field, without another tap. */
    fun want() {
        isStarted = true
        part = readPart()
        if (isEmpty) startOver()
        isWanted = true
        if (isCurrent) onChange() else turn(isAsked = true)
    }

    private fun onState() {
        val state = translator.state
        if (state is TranslationState.Done) {
            result = state
            shown = part?.text?.let { it to choice }
        } else if (state is TranslationState.Failed) {
            result = null
            problem = state.problem
            isWanted = false
        } else {
            return // the old one stays for the moment
        }
        onChange()
    }

    /** The result is in the text field now, in place of [part]. */
    fun onUsed(part: Part, text: String) {
        isWanted = false
        val whole = part.whole.text
        // after a selection, the rest of the text may not be done
        if (!part.isSelected) done.use(whole, whole.replaceRange(part.start, part.end, text), part.start + text.length)
        update()
    }

    /** This is another text field. */
    fun startField() {
        done.reset()
        stop()
    }

    /** Nobody looks at it any more. */
    fun stop() {
        if (!isStarted) return
        isStarted = false
        mainThread.removeCallbacks(update)
        translator.rest()
        part = null
        shown = null
        result = null
        problem = null
        waits = false
        isWanted = false
    }

    fun close() {
        stop()
        translator.close()
    }

    companion object {
        /** How long the user has to pause before the text is translated. */
        const val PAUSE_MS = 400L

        /** The same where it takes no time. */
        const val SHORT_PAUSE_MS = 60L

        /** In characters. More would be too slow to follow. */
        const val LONGEST = 1500
    }
}
