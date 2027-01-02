// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.service.textservice.SpellCheckerService
import android.view.textservice.SentenceSuggestionsInfo
import android.view.textservice.SuggestionsInfo
import android.view.textservice.TextInfo
import android.view.textservice.TextServicesManager
import io.github.cyberowl7.flickwort.typing.Language
import java.util.concurrent.atomic.AtomicInteger

/**
 * Flickwort's spell checker, as Android sees it: it marks mistakes in the text fields of all apps, whatever keyboard is
 * used. The words are checked with the keyboard's engines, in all languages that are turned on.
 */
class SpellChecker : SpellCheckerService() {
    private val preferences by lazy { Preferences(this) }
    private val store by lazy { EngineStore.of(this) }
    private val memory by lazy { WordMemory.of(this) }

    /** The engines that are in use, and the user's own words that they know. Guarded by [lock]. */
    private val engines = HashMap<Language, NativeEngine>()
    private var learned = emptyList<String>()
    private var hidden = emptyList<String>()
    private var isLocked = false
    private var isDestroyed = false
    private val lock = Any()

    private val useLearnedWords = {
        val (words, unwanted) = memory.words to memory.hidden
        synchronized(lock) {
            learned = words
            hidden = unwanted
            engines.values.forEach(::teach)
        }
    }

    private fun teach(engine: NativeEngine) {
        engine.setLearned(learned)
        engine.setHidden(unofferedWords(learned, hidden, isLocked))
    }

    override fun onCreate() {
        super.onCreate()
        memory.load()
        memory.listen(useLearnedWords)
        useLearnedWords()
    }

    override fun onDestroy() {
        memory.stopListening(useLearnedWords)
        synchronized(lock) {
            isDestroyed = true
            engines.keys.forEach(store::giveBack)
            engines.clear()
        }
        super.onDestroy()
    }

    override fun createSession(): Session = Checking()

    /** Returns the engines for the user's languages, with the likeliest one first. */
    private fun enginesFor(locale: String): List<NativeEngine> {
        // whoever talks like a pirate has no use for marks below every word
        if (preferences.lastLanguage?.speech != null && !preferences.previewsSpeech) return emptyList()
        val languages = preferences.languages.filter { it.speech == null }
        val isLockedNow = isPhoneLocked(this)
        synchronized(lock) {
            if (isLockedNow != isLocked) {
                isLocked = isLockedNow
                engines.values.forEach(::teach)
            }
            (engines.keys - languages.toSet()).forEach { unused ->
                engines -= unused
                store.giveBack(unused)
            }
        }
        val likeliest = preferences.lastLanguage ?: Language.of(locale.take(2))
        return languages.sortedByDescending { it == likeliest }.mapNotNull(::engine)
    }

    private fun engine(language: Language): NativeEngine? {
        synchronized(lock) { engines[language] }?.let { return it }
        val borrowed = store.borrow(language) ?: return null
        synchronized(lock) {
            // another session can have been faster
            val other = engines[language]
            if (other != null || isDestroyed) {
                store.giveBack(language)
                return other
            }
            teach(borrowed)
            engines[language] = borrowed
            return borrowed
        }
    }

    /** The text of one app. Everything here is called in a background thread. */
    private inner class Checking : Session() {
        /** Counts the requests that were canceled, so that long ones notice. */
        private val canceled = AtomicInteger()

        override fun onCreate() = Unit

        override fun onCancel() {
            canceled.incrementAndGet()
        }

        override fun onGetSuggestions(textInfo: TextInfo, suggestionsLimit: Int): SuggestionsInfo {
            val text = textInfo.text.orEmpty()
            // a single word: anything else can't be marked with one answer
            val word = check(text, suggestionsLimit).singleOrNull()
            return (word?.let(::describe) ?: NOTHING()).from(textInfo)
        }

        override fun onGetSentenceSuggestionsMultiple(textInfos: Array<TextInfo>, suggestionsLimit: Int) =
            Array(textInfos.size) { index ->
                val info = textInfos[index]
                val words = check(info.text.orEmpty(), suggestionsLimit)
                // Right words are part of the answer, which removes old marks. An empty answer would never be finished.
                if (words.isEmpty()) {
                    SentenceSuggestionsInfo(arrayOf(NOTHING().from(info)), intArrayOf(0), intArrayOf(0))
                } else {
                    SentenceSuggestionsInfo(
                        Array(words.size) { describe(words[it]).from(info) },
                        IntArray(words.size) { words[it].start },
                        IntArray(words.size) { words[it].end - words[it].start },
                    )
                }
            }

        private fun check(text: String, limit: Int): List<CheckedWord> {
            if (text.isBlank()) return emptyList()
            val before = canceled.get()
            return checkSpelling(this@SpellChecker, enginesFor(locale.orEmpty()), text, limit) { canceled.get() != before }
        }

        private fun describe(word: CheckedWord): SuggestionsInfo {
            val mark = when (word.verdict) {
                Verdict.RIGHT -> return SuggestionsInfo(SuggestionsInfo.RESULT_ATTR_IN_THE_DICTIONARY, null)
                Verdict.MISSPELLED -> SuggestionsInfo.RESULT_ATTR_LOOKS_LIKE_TYPO
                // apps that can't show grammar mistakes still get a mark
                Verdict.WRONG_WORD -> if (showsGrammar()) GRAMMAR_ERROR else SuggestionsInfo.RESULT_ATTR_LOOKS_LIKE_TYPO
            }
            val certain = if (word.isCertain) SuggestionsInfo.RESULT_ATTR_HAS_RECOMMENDED_SUGGESTIONS else 0
            return SuggestionsInfo(mark or certain, word.suggestions.toTypedArray())
        }

        private fun showsGrammar() =
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && supportedAttributes and GRAMMAR_ERROR != 0
    }

    companion object {
        /** [SuggestionsInfo.RESULT_ATTR_LOOKS_LIKE_GRAMMAR_ERROR], which older versions don't know. */
        private const val GRAMMAR_ERROR = 0x0008

        /** Says nothing about a text. */
        private val NOTHING = { SuggestionsInfo(0, null) }

        private fun SuggestionsInfo.from(info: TextInfo) = apply { setCookieAndSequence(info.cookie, info.sequence) }

        /** Whether Flickwort is the spell checker of this phone, or null if Android doesn't say. */
        fun isChosen(context: Context): Boolean? {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
            val manager = context.getSystemService(TextServicesManager::class.java) ?: return null
            return manager.isSpellCheckerEnabled && manager.currentSpellCheckerInfo?.packageName == context.packageName
        }

        /** Opens the settings where the user chooses the spell checker. Not every phone has them in the same place. */
        fun openSettings(context: Context) {
            val page = Intent(Intent.ACTION_MAIN)
                .setClassName("com.android.settings", "com.android.settings.Settings\$SpellCheckersSettingsActivity")
            runCatching { context.startActivity(page) }
                .recoverCatching { context.startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)) }
                .recoverCatching { context.startActivity(Intent(Settings.ACTION_SETTINGS)) }
        }
    }
}
