// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import android.content.res.AssetFileDescriptor
import io.github.cyberowl7.flickwort.typing.Capitals
import io.github.cyberowl7.flickwort.typing.FinishedWord
import io.github.cyberowl7.flickwort.typing.Key
import io.github.cyberowl7.flickwort.typing.KeyAction
import io.github.cyberowl7.flickwort.typing.PathPoint
import io.github.cyberowl7.flickwort.typing.StrokeSentence
import io.github.cyberowl7.flickwort.typing.StrokeWord
import io.github.cyberowl7.flickwort.typing.SuggestionEngine
import io.github.cyberowl7.flickwort.typing.Suggestions
import io.github.cyberowl7.flickwort.typing.Touch
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write

enum class Verdict {
    RIGHT,

    /** Not a word, or not written like this. */
    MISSPELLED,

    /** A word, but not the one that was meant here. */
    WRONG_WORD,
}

/** A word of a text from [start] to [end], and what it could be instead if it is not right, best first. */
data class CheckedWord(
    val start: Int,
    val end: Int,
    val verdict: Verdict = Verdict.RIGHT,
    /** Whether the first suggestion is certain. */
    val isCertain: Boolean = false,
    val suggestions: List<String> = emptyList(),
)

/**
 * The Rust engine. Several threads can ask at the same time, but whoever changes it has to wait until they are done.
 *
 * It reads its data right from the files instead of copying them into memory, so they must not be compressed. They can be
 * closed as soon as the engine is there.
 *
 * @param words the words and how common they are, as in `words_en.bin`
 * @param context how often words follow each other, as in `context_en.bin`, or null to look only at the word itself
 * @param net the network that judges a word by the words around it, as in `net_en.bin`, or null to go by [context] alone
 */
class NativeEngine(
    words: AssetFileDescriptor,
    context: AssetFileDescriptor?,
    net: AssetFileDescriptor?,
) : SuggestionEngine, AutoCloseable {
    private var handle = listOf(words, context, net).let { files ->
        create(
            IntArray(files.size) { files[it]?.parcelFileDescriptor?.fd ?: NO_FILE },
            LongArray(files.size) { files[it]?.startOffset ?: 0 },
            LongArray(files.size) { files[it]?.length ?: 0 },
        )
    }
    private val lock = ReentrantReadWriteLock()

    init {
        check(handle != 0L) { "the words are unreadable" }
    }

    /**
     * The engines that answer whatever this one is asked: itself, the ones of all languages that the next word can be in,
     * the likeliest first, or only the one of another language on the same keys. They must have the same keyboard.
     */
    @Volatile
    var speakers: List<NativeEngine> = listOf(this)

    /**
     * The engines of languages that the user has to switch to first. They change nothing about what is typed, but their
     * words are not the user's own either, so they are not learned.
     */
    @Volatile
    var resting: List<NativeEngine> = emptyList()

    /** What the user tends to write, or null to offer only what anyone may write. It changes no corrections. */
    @Volatile
    var habits: NativeHabits? = null

    /** Reads whole sentences in this language, or null as long as nothing can. */
    @Volatile
    var networks: SentenceNetworks? = null

    override fun setKeyboard(keys: List<Key>, keyWidth: Float, keyHeight: Float) = lock.write {
        check(handle != 0L)
        // a digit can be hit instead of the letter below it
        val chars = keys.mapNotNull { key ->
            val char = (key.action as? KeyAction.Type)?.char?.takeIf { it.isLetterOrDigit() }
            char?.let { it to key }
        }
        setKeyboard(
            handle,
            chars.joinToString("") { (char, _) -> char.toString() },
            FloatArray(chars.size) { chars[it].second.centerX },
            FloatArray(chars.size) { chars[it].second.centerY },
            keyWidth,
            keyHeight,
        )
    }

    /** Replaces the user's own words, which are never corrected. */
    fun setLearned(words: List<String>) = lock.write {
        check(handle != 0L)
        setLearned(handle, words.joinToString("\n"))
    }

    /** Replaces the words that the user does not want to see. They are neither offered nor changed. */
    fun setHidden(words: List<String>) = lock.write {
        check(handle != 0L)
        setHidden(handle, words.joinToString("\n"))
    }

    /** Replaces the words of the packs that the user turned on, as in `pack_gaming_en.txt`. They are never corrected. */
    fun setPacks(words: String) = lock.write {
        check(handle != 0L)
        setPacks(handle, words)
    }

    /** Whether to treat rude words like all others. Until this is called they are neither offered nor changed. */
    fun allowRude(allowed: Boolean) = lock.write {
        check(handle != 0L)
        allowRude(handle, allowed)
    }

    /** Says how many other languages the user would rather write in. This one needs clearer signs than those then. */
    fun setRank(rank: Int) = lock.write {
        check(handle != 0L)
        setRank(handle, rank)
    }

    override fun suggest(touches: List<Touch>, before: String, limit: Int): Suggestions {
        val points = Points(placesOf(touches))
        val found = rescued(arrayOf<String?>(null)) {
            withHabits { handles, habits ->
                suggest(handles, habits, typed(touches), points.xs, points.ys, points.times, before, limit)
            }
        }
        val (words, correction) = found.drop(1).filterNotNull() to found[0]
        val sorted = if (correction == null && words.size > 1) NativeGrammar.prefer(speakers, before, words) else null
        return Suggestions(sorted ?: words, correction)
    }

    override fun rejoin(first: List<Touch>, space: Touch, second: List<Touch>, before: String): String? = withSpeakers(null) { handles ->
        val all = first + space + second
        val points = Points(placesOf(all))
        rejoin(handles, first.size, typed(all), points.xs, points.ys, points.times, before)
    }

    override fun revise(words: List<FinishedWord>, before: String, ends: Boolean): List<String?> = withSpeakers(words.map { null }) { handles ->
        val touches = words.flatMap { it.touches }
        val points = Points(words.flatMap { word -> placesOf(word.touches) + word.path })
        revise(
            handles,
            Array(words.size) { words[it].shown },
            typed(touches),
            IntArray(words.size) { words[it].touches.size },
            IntArray(words.size) { words[it].path.size },
            points.xs,
            points.ys,
            points.times,
            before,
            ends,
        ).toList()
    }

    /** Whether the last sentence of [text] is certainly a question. [text] ends before the mark. */
    fun isQuestion(text: String) = readSentence(text) { it.marks?.isQuestion(text) } == true

    /** The places of the spaces in [text] that a comma certainly belongs before, in order. [text] ends with a finished word. */
    fun missingCommas(text: String) = readSentence(text) { networks -> networks.commas?.missing(text)?.ifEmpty { null } }.orEmpty()

    /** Asks the networks of the language that the last sentence of [text] is in. They answer null for nothing. */
    private fun <T : Any> readSentence(text: String, ask: (SentenceNetworks) -> T?): T? = rescued(null) {
        val speakers = speakers
        val answers = speakers.mapNotNull { it.networks }.distinct().associateWith(ask)
        // which language it is takes longer to find out, and most of the time there is no answer in any
        if (answers.values.all { it == null || it == false }) return@rescued null
        val language = reading(speakers) { handles, open -> open.getOrNull(languageOf(handles, text.wellFormed())) }
        answers[language?.networks]
    }

    override fun mend(text: String, ends: Boolean) = NativeGrammar.mend(speakers, text, ends)

    override fun glide(path: List<PathPoint>, capitals: Capitals, before: String, limit: Int): List<String> = withSpeakers(emptyList()) { handles ->
        val points = Points(path)
        glide(handles, points.xs, points.ys, points.times, capitals.ordinal, before, limit).toList()
    }

    override fun glideSentence(path: List<PathPoint>, capitals: Capitals, before: String): StrokeSentence = withSpeakers(StrokeSentence(emptyList(), 0)) { handles ->
        val points = Points(path)
        val (texts, numbers) = glideSentence(handles, points.xs, points.ys, points.times, capitals.ordinal, before)
        val places = numbers as IntArray
        val words = (texts as Array<*>).mapIndexed { index, text -> StrokeWord(text as String, places[1 + 2 * index], places[2 + 2 * index]) }
        StrokeSentence(words, settled = places[0])
    }

    override fun next(before: String, capitals: Capitals, limit: Int): List<String> = rescued(emptyList()) {
        withHabits { handles, habits -> next(handles, habits, before, capitals.ordinal, limit).toList() }
    }

    // if the engine fails at a word, it is better not learned
    override fun knows(word: String): Boolean = withSpeakers(true) { handles -> knows(handles, word) }

    override fun isSlip(word: String, before: String): Boolean =
        withSpeakers(true) { handles -> isSlip(handles, word, before) } ||
            rescued(true) { reading(resting) { handles -> handles.isNotEmpty() && knows(handles, word) } }

    private fun <T> withHabits(ask: (LongArray, Long) -> T): T {
        val askAll = { habits: Long -> speaking { handles -> ask(handles, habits) } }
        return habits.let { if (it == null) askAll(0) else it.reading(askAll) }
    }

    /** Answers [instead] if the engine fails. */
    private inline fun <T> withSpeakers(instead: T, ask: (LongArray) -> T): T = rescued(instead) { speaking(ask) }

    private inline fun <T> speaking(ask: (LongArray) -> T): T = reading(speakers) { handles ->
        check(handles.isNotEmpty())
        ask(handles)
    }

    private fun typed(touches: List<Touch>) = touches.joinToString("") { it.typed.toString() }
    private fun placesOf(touches: List<Touch>) = touches.map { PathPoint(it.x, it.y, it.timeMs) }

    /** Where and when the finger was, as the engine takes it. */
    private class Points(points: List<PathPoint>) {
        val xs = FloatArray(points.size) { points[it].x }
        val ys = FloatArray(points.size) { points[it].y }
        val times = LongArray(points.size) { points[it].timeMs }
    }

    override fun close() = lock.write {
        if (handle != 0L) destroy(handle)
        handle = 0
    }

    companion object {
        init {
            System.loadLibrary("flickwort")
        }

        /**
         * Checks the spelling of all words of [text], each sentence in the language of [engines] that it is in. The first
         * one is the likeliest. Engines that were closed are left out.
         */
        fun check(engines: List<NativeEngine>, text: String, limit: Int): List<CheckedWord> = rescued(emptyList()) {
            val result = reading(engines) { handles ->
                if (handles.isEmpty()) return emptyList()
                check(handles, text.wellFormed(), limit)
            }
            read(result) { start, end, verdict, isCertain, suggestions ->
                CheckedWord(start, end, Verdict.entries[verdict], isCertain, suggestions)
            }
        }

        /**
         * Makes something of each part of a text that the engine has judged. The [result] is an [IntArray] with the start, the
         * end, the kind, whether the first string is certain, and the number of strings of each, and an array with all strings.
         */
        internal inline fun <T> read(result: Array<Any>, make: (Int, Int, Int, Boolean, List<String>) -> T): List<T> {
            val numbers = (result[0] as IntArray).asList()
            val strings = (result[1] as Array<*>).filterIsInstance<String>()
            var next = 0
            return List(numbers.size / NUMBERS_PER_PART) { index ->
                val (start, end, kind, isCertain, count) =
                    numbers.subList(index * NUMBERS_PER_PART, (index + 1) * NUMBERS_PER_PART)
                next += count
                make(start, end, kind, isCertain != 0, strings.subList(next - count, next))
            }
        }

        /** Which of [engines] has the language that [text] is certainly in, or null if that can't be said yet. */
        fun settled(engines: List<NativeEngine>, text: String): NativeEngine? = rescued(null) {
            reading(engines) { handles ->
                // without one of them, nobody knows whose place is whose
                if (handles.size == engines.size) engines.getOrNull(settled(handles, text.wellFormed())) else null
            }
        }

        /** Which of [engines], which can't be empty, has the language that [text] is most likely in. */
        fun guessed(engines: List<NativeEngine>, text: String): NativeEngine = rescued(engines.first()) {
            reading(engines) { handles ->
                if (handles.size == engines.size) engines[guessed(handles, text.wellFormed())] else engines.first()
            }
        }

        /** Asks several engines at once, while nobody can change them. Those that were closed are left out. */
        internal inline fun <T> reading(engines: List<NativeEngine>, ask: (LongArray) -> T): T =
            reading(engines) { handles, _ -> ask(handles) }

        /** The same, and also passes on which of them are not closed. */
        internal inline fun <T> reading(engines: List<NativeEngine>, ask: (LongArray, List<NativeEngine>) -> T): T {
            // always in the same order, so that two threads never wait for each other
            val locks = engines.sortedBy(System::identityHashCode).map { it.lock.readLock() }
            locks.forEach { it.lock() }
            try {
                val open = engines.filter { it.handle != 0L }
                return ask(LongArray(open.size) { open[it].handle }, open)
            } finally {
                locks.forEach { it.unlock() }
            }
        }

        private const val NUMBERS_PER_PART = 5

        /** Returns the verdict and the suggestions for each word, as [read] takes them. */
        @JvmStatic
        private external fun check(handles: LongArray, text: String, limit: Int): Array<Any>

        private const val NO_FILE = -1

        /**
         * Takes a part of three open files each, for the words, the context and the network. The last two can be [NO_FILE].
         * Returns zero if the first one has no words.
         */
        @JvmStatic
        private external fun create(files: IntArray, starts: LongArray, lengths: LongArray): Long

        @JvmStatic
        private external fun destroy(handle: Long)

        @JvmStatic
        private external fun setKeyboard(handle: Long, letters: String, xs: FloatArray, ys: FloatArray, keyWidth: Float, keyHeight: Float)

        @JvmStatic
        private external fun setLearned(handle: Long, words: String)

        @JvmStatic
        private external fun setPacks(handle: Long, words: String)

        @JvmStatic
        private external fun setHidden(handle: Long, words: String)

        @JvmStatic
        private external fun allowRude(handle: Long, allowed: Boolean)

        @JvmStatic
        private external fun setRank(handle: Long, rank: Int)

        /**
         * Returns the correction, or null if there is none, and then the words to offer.
         *
         * @param habits the handle of [NativeHabits], or zero
         */
        @JvmStatic
        private external fun suggest(
            handles: LongArray, habits: Long, typed: String, xs: FloatArray, ys: FloatArray, times: LongArray, before: String,
            limit: Int,
        ): Array<String?>

        /**
         * Returns what two words should be if the space between them was a slip, or null.
         *
         * @param firstLength how many of the taps are the first word. The next one is the space.
         */
        @JvmStatic
        private external fun rejoin(
            handles: LongArray, firstLength: Int, typed: String, xs: FloatArray, ys: FloatArray, times: LongArray, before: String,
        ): String?

        /**
         * Returns for each word what it should be, or null if it can stay.
         *
         * @param typed the characters of all taps
         * @param tapCounts how many of the points are taps of each word, which come first
         * @param pathCounts how many of the points are the path of each word
         */
        @JvmStatic
        private external fun revise(
            handles: LongArray, shown: Array<String>, typed: String, tapCounts: IntArray, pathCounts: IntArray,
            xs: FloatArray, ys: FloatArray, times: LongArray, before: String, ends: Boolean,
        ): Array<String?>

        @JvmStatic
        private external fun glide(
            handles: LongArray, xs: FloatArray, ys: FloatArray, times: LongArray, capitals: Int, before: String, limit: Int,
        ): Array<String>

        /** @param habits the handle of [NativeHabits], or zero */
        @JvmStatic
        private external fun next(handles: LongArray, habits: Long, before: String, capitals: Int, limit: Int): Array<String>

        /** Returns the place of the engine whose language it is, or -1. */
        @JvmStatic
        private external fun settled(handles: LongArray, text: String): Int

        /** Returns the place of the engine whose language it most likely is. */
        @JvmStatic
        private external fun guessed(handles: LongArray, text: String): Int

        /** The same for the last sentence, or -1 if no networks have learned its language. */
        @JvmStatic
        private external fun languageOf(handles: LongArray, text: String): Int

        /**
         * Returns an array with the words of a stroke, and an [IntArray] with how many of them are certain and then the first
         * and the last point of each.
         */
        @JvmStatic
        private external fun glideSentence(
            handles: LongArray,
            xs: FloatArray,
            ys: FloatArray,
            times: LongArray,
            capitals: Int,
            before: String,
        ): Array<Any>

        @JvmStatic
        private external fun knows(handles: LongArray, word: String): Boolean

        @JvmStatic
        private external fun isSlip(handles: LongArray, word: String, before: String): Boolean
    }
}
