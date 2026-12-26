// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.provider.UserDictionary
import android.util.Log
import java.util.concurrent.Executors

/**
 * The text of a field, or the part of it that the app shares.
 *
 * @param offset where [text] begins in the field
 * @param cursor where the cursor or the end of the selection is in [text]
 */
data class WholeText(val text: String, val offset: Int, val cursor: Int)

/**
 * A mistake in a text field.
 *
 * @param start where it begins in the field, and [end] where it ends
 */
data class Mistake(val word: String, val start: Int, val end: Int, val suggestions: List<String>)

/**
 * Finds the mistakes in a text field for the keyboard, in apps that have no spell checker of their own.
 * Only for the main thread, but it checks in the background.
 */
class Proofreader(private val context: Context, private val engines: () -> List<NativeEngine>) {
    private val mainThread = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()

    /** The words that the user wants to keep in this text field, in lowercase. */
    private val kept = HashSet<String>()

    /** Changes when the answer to an earlier request no longer matters. */
    @Volatile
    private var request = 0

    /** Checks the text that [read] returns after a pause, or right away, and passes the mistakes on in their order. */
    fun check(waits: Boolean, read: () -> WholeText?, onResult: (WholeText, List<Mistake>) -> Unit) {
        cancel()
        val own = request
        mainThread.postDelayed({
            val whole = read() ?: return@postDelayed
            val engines = engines()
            val kept = kept.toSet()
            worker.execute {
                val words = checkSpelling(context, engines, whole.near(), SUGGESTIONS) { own != request }
                val mistakes = words.filter { it.verdict != Verdict.RIGHT }.map { found ->
                    val (start, end) = found.start + whole.nearStart() to found.end + whole.nearStart()
                    Mistake(whole.text.substring(start, end), start + whole.offset, end + whole.offset, found.suggestions)
                }
                mainThread.post { if (own == request) onResult(whole, mistakes.filter { it.word.lowercase() !in kept }) }
            }
        }, if (waits) PAUSE_MS else 0)
    }

    fun keep(word: String) {
        kept += word.lowercase()
    }

    /** The user is in another text field now. */
    fun startField() {
        cancel()
        kept.clear()
    }

    fun cancel() {
        request++
        mainThread.removeCallbacksAndMessages(null)
    }

    fun close() {
        cancel()
        worker.shutdown()
    }

    private companion object {
        const val PAUSE_MS = 500L
        const val SUGGESTIONS = 3

        /** How much text before and after the cursor to check. */
        const val REACH = 5000

        fun WholeText.nearStart() = (cursor - REACH).coerceAtLeast(0)
            .let { start -> if (start == 0) 0 else text.indexOf(' ', start).takeIf { it in start until cursor } ?: start }

        fun WholeText.near() = text.substring(nearStart(), (cursor + REACH).coerceAtMost(text.length))
    }
}

/**
 * Checks all words of [text], except for the ones that the user added to Android's own dictionary. Not for the main thread.
 */
internal fun checkSpelling(
    context: Context,
    engines: List<NativeEngine>,
    text: String,
    limit: Int,
    isCanceled: () -> Boolean,
): List<CheckedWord> {
    if (text.isBlank() || engines.isEmpty()) return emptyList()
    val words = ArrayList<CheckedWord>()
    // the keyboard may have to wait for one part, but never for a whole book
    for (part in partsOf(text)) {
        if (isCanceled()) break
        val checked = NativeEngine.check(engines, text.substring(part), limit)
        checked.mapTo(words) { it.copy(start = part.first + it.start, end = part.first + it.end) }
    }
    if (words.all { it.verdict == Verdict.RIGHT }) return words
    val dictionary = userDictionary(context)
    return words.map { word ->
        val isOwn = word.verdict != Verdict.RIGHT && text.substring(word.start, word.end).lowercase() in dictionary
        if (isOwn) CheckedWord(word.start, word.end) else word
    }
}

/** The words that the user added to Android's own dictionary, for example from the menu of a marked word. */
private fun userDictionary(context: Context): Set<String> = try {
    val columns = arrayOf(UserDictionary.Words.WORD)
    context.contentResolver.query(UserDictionary.Words.CONTENT_URI, columns, null, null, null)?.use {
        buildSet { while (it.moveToNext()) it.getString(0)?.let { word -> add(word.lowercase()) } }
    }.orEmpty()
} catch (error: RuntimeException) {
    // only the active keyboard and spell checker may read it, and some phones have none
    Log.w("Flickwort", "the user's dictionary is unreadable", error)
    emptySet()
}

/**
 * This text with another character in place of halves of emojis and of zeros, which can't be passed on to the engine: every
 * place that it finds behind them would be wrong. Apps and [partsOf] can cut an emoji in half.
 */
internal fun String.wellFormed(): String {
    val isWrong = { index: Int ->
        val char = this[index]
        char == '\u0000' || char.isHighSurrogate() && getOrNull(index + 1)?.isLowSurrogate() != true ||
            char.isLowSurrogate() && getOrNull(index - 1)?.isHighSurrogate() != true
    }
    if (indices.none(isWrong)) return this
    return String(CharArray(length) { if (isWrong(it)) '\uFFFD' else this[it] })
}

/** How long the parts of a text are that are checked at once. */
private const val PART = 600

/** Splits [text] into parts of about [PART] characters, at the end of a line, a sentence or a word if there is one. */
internal fun partsOf(text: String): List<IntRange> {
    val parts = ArrayList<IntRange>()
    var start = 0
    while (text.length - start > PART) {
        val part = text.substring(start, start + PART)
        val end = listOf(part.lastIndexOf('\n'), part.lastIndexOf(". ") + 1, part.lastIndexOf(' ')).firstOrNull { it > 0 }
        val length = if (end == null) PART else end + 1
        parts += start until start + length
        start += length
    }
    if (start < text.length) parts += start until text.length
    return parts
}
