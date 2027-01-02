// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.StringRes
import io.github.cyberowl7.flickwort.typing.Language
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** A translated [text], and the language that it was in before. */
data class Translation(val text: String, val from: String)

/**
 * Why there is no translation.
 *
 * @param message can name the translator
 * @param isForSettings whether the user can do something about it there. Otherwise, all they can do is to try again.
 */
enum class TranslationProblem(@param:StringRes val message: Int, val isForSettings: Boolean = false) {
    /** A language is not on the phone. */
    MISSING(R.string.translate_missing, isForSettings = true),
    KEY(R.string.translate_key_refused, isForSettings = true),
    LIMIT(R.string.translate_limit),
    CONNECTION(R.string.translate_no_connection),
    TOO_LONG(R.string.translate_too_long),
    OTHER(R.string.translate_failed),
}

class TranslationException(val problem: TranslationProblem, cause: Throwable? = null) : Exception(problem.name, cause)

/** Something that translates. Languages are ISO 639 codes. */
interface TranslationService {
    /** What the user knows it by. */
    val title: String

    /** What it can translate into. */
    val languages: Collection<String>

    /** Which language [text] is in, or null if [translate] finds that out. Can take a while. */
    fun languageOf(text: String): String? = null

    /**
     * Translates [text] and waits for that. Returns null if it was [cancelled].
     *
     * @param from null to find that out
     * @throws TranslationException if it didn't work
     */
    fun translate(text: String, from: String?, to: String, cancelled: AtomicBoolean): Translation?
}

/**
 * Translates without any network, by way of English if it has to. The networks are only in memory until [rest].
 *
 * @param typed the only languages that a text can be in, or null if it can be in all that the phone has
 */
class PhoneTranslator(
    private val context: Context,
    private val typed: (() -> List<Language>)? = null,
    private val spoken: () -> Language?,
) : TranslationService {
    private val loaded = LinkedHashMap<String, NativeTranslator>()
    private val store by lazy { EngineStore.of(context) }

    override val title: String get() = context.getString(R.string.translate_on_phone)
    override val languages: Collection<String>
        get() = Edition.translated(context).let { if (it.isEmpty()) it else listOf(ENGLISH) + it }

    override fun languageOf(text: String): String {
        val here = languages
        val spoken = spoken()
        val possible = typed?.invoke() ?: Language.entries.filter { it.code in here }
        if (typed != null && possible.size < 2) return possible.firstOrNull()?.code ?: ENGLISH
        val known = possible.filter { Edition.has(context, it) }.sortedByDescending { it == spoken }
        val engines = known.mapNotNull { language -> store.borrow(language)?.let { language to it } }
        try {
            val sample = text.take(SAMPLE)
            if (engines.isEmpty()) return ENGLISH
            val guess = NativeEngine.guessed(engines.map { it.second }, sample)
            // in the online edition, a language can be translated without its words being here to recognize it
            val unknown = if (typed == null) here.find { code -> known.none { it.code == code } } else null
            if (unknown != null) {
                val words = NativeEngine.check(listOf(guess), sample, limit = 0)
                if (words.count { it.verdict == Verdict.MISSPELLED } * 2 > words.size) return unknown
            }
            return engines.first { it.second == guess }.first.code
        } finally {
            engines.forEach { store.giveBack(it.first) }
        }
    }

    override fun translate(text: String, from: String?, to: String, cancelled: AtomicBoolean): Translation? {
        val source = from ?: languageOf(text)
        var translated = text
        for ((first, second) in steps(source, to)) {
            translated = translate(translated, "translate_${first}_$second", cancelled) ?: return null
        }
        return Translation(translated, source)
    }

    @Synchronized
    private fun translate(text: String, name: String, cancelled: AtomicBoolean): String? {
        if (cancelled.get()) return null
        try {
            val translator = loaded.remove(name) ?: load(name)
            loaded[name] = translator // now the last one
            return translator.translate(text, cancelled)
        } catch (error: TranslationException) {
            throw error
        } catch (error: Exception) {
            throw TranslationException(TranslationProblem.OTHER, error)
        } catch (error: UnsatisfiedLinkError) {
            throw TranslationException(TranslationProblem.OTHER, error)
        }
    }

    private fun load(name: String): NativeTranslator {
        while (loaded.size >= MOST_LOADED) loaded.remove(loaded.keys.first())?.close()
        val open = { file: String -> Edition.openTranslation(context, file) ?: throw TranslationException(TranslationProblem.MISSING) }
        val pieces = open("$name.pieces").use { it.readBytes() }
        return open("$name.model").use { NativeTranslator(it, pieces) }
    }

    /** Frees the memory. Waits for a translation that is going on. */
    @Synchronized
    fun rest() {
        loaded.values.forEach(NativeTranslator::close)
        loaded.clear()
    }

    companion object {
        const val ENGLISH = "en"

        /** How much of the text tells its language. */
        private const val SAMPLE = 500

        /** Between two languages other than English, it takes two. */
        private const val MOST_LOADED = 2

        /** The translations that lead [from] one language [to] another. */
        fun steps(from: String, to: String) = when {
            from == to -> emptyList()
            from == ENGLISH || to == ENGLISH -> listOf(from to to)
            else -> listOf(from to ENGLISH, ENGLISH to to)
        }
    }
}

/** What the translator is about to say. */
sealed interface TranslationState {
    data object Running : TranslationState
    data class Done(val translation: Translation, val to: String) : TranslationState
    data class Failed(val problem: TranslationProblem) : TranslationState
}

/** Translates in the background for the keyboard. Only for the main thread. */
class TextTranslator(
    private val context: Context,
    private val preferences: Preferences,
    spoken: () -> Language?,
    typed: (() -> List<Language>)? = null,
    private val onChange: () -> Unit,
) {
    private val phone = PhoneTranslator(context, typed, spoken)

    /** More than one thread, because an answer from the network that nobody waits for any more can still take a while. */
    private val workers = Executors.newCachedThreadPool()
    private val mainThread = Handler(Looper.getMainLooper())
    private var cancelled = AtomicBoolean()

    /** The language of the text if the user has said so. Otherwise, it is found out. */
    var from: String? = null
        set(value) {
            field = value
            source = value
        }

    /** The language that the text most likely is in, or null as long as nobody knows. */
    var source: String? = null
        private set

    var state: TranslationState = TranslationState.Running
        private set

    /** Whether there will be another [state] in a moment. */
    val isRunning get() = state == TranslationState.Running && !cancelled.get()

    /** The user's service in the online edition, if there is one. */
    private val online get() = Edition.translationService(context, preferences)

    val service: TranslationService get() = online?.takeIf { preferences.translatesOnline } ?: phone

    /** The one to change to, or null if there is only one. */
    val otherService: TranslationService? get() = online?.let { if (preferences.translatesOnline) phone else it }

    fun switchService() {
        preferences.translatesOnline = !preferences.translatesOnline
    }

    /** What the user may want to translate into, the language of the last time first. */
    val targets: List<String>
        get() {
            val possible = service.languages
            return preferences.recentTargets.filter { it in chosenTargets } + chosenTargets.filter { it !in preferences.recentTargets } + possible.filter { it !in chosenTargets }
        }

    /** The ones that the user wants to see, always in the same order. */
    val chosenTargets: List<String> get() = service.languages.let { possible -> preferences.translationTargets.filter { it in possible } }

    /** Translates [text] into the first one of [targets] that it is not in already. */
    fun translate(text: String) {
        val (service, from, targets) = Triple(service, from, targets)
        run(isTooLong = text.length > LONGEST) { own -> translateInto(targets, service, text, from, own) }
    }

    /** Turns [text] into what the user has chosen for the preview. What is only for fun never leaves the phone. */
    fun turn(text: String, choice: PreviewChoice) {
        val service = if (choice.speech == null) service else phone
        run(isTooLong = text.length > LivePreview.LONGEST) { own -> turnInto(choice, service, text, own) }
    }

    private fun run(isTooLong: Boolean, work: (AtomicBoolean) -> TranslationState.Done?) {
        cancel()
        val own = AtomicBoolean()
        cancelled = own
        state = if (isTooLong) TranslationState.Failed(TranslationProblem.TOO_LONG) else TranslationState.Running
        onChange()
        if (state != TranslationState.Running) return
        workers.execute {
            val result = try {
                work(own)
            } catch (error: TranslationException) {
                // the whole error could have a part of the text in it
                Log.e("Flickwort", "no translation: ${error.problem}, ${error.cause?.javaClass?.simpleName}")
                TranslationState.Failed(error.problem)
            } catch (error: RuntimeException) {
                Log.e("Flickwort", "no translation: ${error.javaClass.simpleName}")
                TranslationState.Failed(TranslationProblem.OTHER)
            }
            mainThread.post {
                if (result == null || own.get()) return@post
                state = result
                if (result is TranslationState.Done) source = result.translation.from.ifEmpty { null }
                onChange()
            }
        }
    }

    /** Forgets the text. */
    fun cancel() = cancelled.set(true)

    /** Nobody looks at translations any more. */
    fun rest() {
        cancel()
        workers.execute(phone::rest)
    }

    fun close() {
        rest()
        workers.shutdown()
    }

    companion object {
        /** In characters. That takes some seconds on the phone. */
        const val LONGEST = 5000
    }
}

/**
 * Lets [service] translate [text] into the first one of [targets] that it is not in already. Only the space around it stays
 * as it is. Returns null if it was [cancelled].
 */
internal fun translateInto(
    targets: List<String>,
    service: TranslationService,
    text: String,
    from: String?,
    cancelled: AtomicBoolean,
): TranslationState.Done? {
    val inner = text.trim()
    val source = from ?: service.languageOf(inner)
    val into = { to: String ->
        service.translate(inner, source, to, cancelled)?.let { found ->
            val start = text.indexOf(inner)
            TranslationState.Done(found.copy(text = text.take(start) + found.text.trim() + text.drop(start + inner.length)), to)
        }
    }
    val possible = targets.filter { it != source }
    val first = possible.firstOrNull() ?: throw TranslationException(TranslationProblem.MISSING)
    val done = into(first) ?: return null
    // only the service has found out which language it is
    val next = possible.getOrNull(1)
    return if (source == null && done.translation.from == first && next != null) into(next) else done
}

/** What people who use the phone in its current language call the one with this [code]. */
fun languageName(context: Context, code: String): String {
    val shown = context.resources.configuration.locales[0]
    return Locale.forLanguageTag(code).getDisplayLanguage(shown).replaceFirstChar { it.titlecase(shown) }
}
