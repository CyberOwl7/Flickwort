// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.provider.UserDictionary
import android.util.Log
import io.github.cyberowl7.flickwort.typing.Speech
import java.util.concurrent.Executors

/**
 * The text of a field, or the part of it that the app shares.
 *
 * @param offset where [text] begins in the field
 * @param cursor where the cursor or the end of the selection is in [text]
 * @param selected how many characters before the [cursor] are selected
 */
data class WholeText(val text: String, val offset: Int, val cursor: Int, val selected: Int = 0)

/**
 * Finds what to fix in a text field for the keyboard. Only for the main thread, but it checks in the background.
 *
 * @param engines the ones of all languages, the likeliest first
 * @param readsSentences whether to look for more than misspelled words
 * @param speech what to turn the text into instead, or null to look for mistakes
 */
class Proofreader(
    private val context: Context,
    private val engines: () -> List<NativeEngine>,
    private val readsSentences: () -> Boolean,
    private val speech: () -> Speech?,
) {
    private val mainThread = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()

    /** What the user wants to keep in this text field, see [nameOf]. */
    private val kept = HashSet<String>()

    /** What was found in each part of the text, because most of them stay the same while the user writes. Only for the [worker]. */
    private val known = object : LinkedHashMap<Any, List<Fix>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: Map.Entry<Any, List<Fix>>) = size > MOST_KNOWN
    }

    /** Changes when the answer to an earlier request no longer matters. */
    @Volatile
    private var request = 0

    /**
     * Checks the text that [read] returns after a pause, or right away, and passes on what to fix in it in order. The places
     * of that are counted from the start of the [WholeText].
     */
    fun check(waits: Boolean, read: () -> WholeText?, onResult: (WholeText, List<Fix>) -> Unit) {
        cancel()
        val own = request
        mainThread.postDelayed({
            val whole = read() ?: return@postDelayed
            val (engines, readsSentences, speech) = Triple(engines(), readsSentences(), speech())
            worker.execute {
                val fixes = if (speech != null) translate(whole.text, speech) else find(whole, engines, readsSentences) { own != request }
                mainThread.post { if (own == request) onResult(whole, fixes.filter { nameOf(it, whole.text) !in kept }) }
            }
        }, if (waits) PAUSE_MS else 0)
    }

    private fun translate(text: String, speech: Speech) =
        speech.changesIn(text).map { Fix(it.start, it.end, listOf(it.text), FixKind.SPELLING, isCertain = true) }

    private fun find(whole: WholeText, engines: List<NativeEngine>, readsSentences: Boolean, isCanceled: () -> Boolean): List<Fix> {
        val fixes = ArrayList<Fix>()
        // always the same parts, wherever the cursor is
        for (part in partsOf(whole.text, PART)) {
            if (part.last < whole.cursor - REACH || part.first > whole.cursor + REACH) continue
            if (isCanceled()) return emptyList()
            val text = whole.text.substring(part)
            val networks = if (readsSentences) engines.map { it.networks } else null // they can still be loading
            val found = known.getOrPut(Triple(engines, networks, text)) {
                if (readsSentences) NativeGrammar.proofread(engines, text) else misspelled(engines, text)
            }
            found.mapTo(fixes) { it.copy(start = part.first + it.start, end = part.first + it.end) }
        }
        if (fixes.none { it.kind == FixKind.SPELLING }) return fixes
        val dictionary = userDictionary(context)
        return fixes.filter { it.kind != FixKind.SPELLING || whole.text.substring(it.start, it.end).lowercase() !in dictionary }
    }

    private fun misspelled(engines: List<NativeEngine>, text: String): List<Fix> {
        if (engines.isEmpty()) return emptyList()
        val words = NativeEngine.check(engines, text, SUGGESTIONS).filter { it.verdict != Verdict.RIGHT && it.suggestions.isNotEmpty() }
        return words.map { Fix(it.start, it.end, it.suggestions, FixKind.SPELLING, it.isCertain) }
    }

    /** The user wants to keep what [fix] would change in [text]. */
    fun keep(fix: Fix, text: String) {
        kept += nameOf(fix, text)
    }

    /** What tells [fix] from others, also after the rest of the [text] has changed. A misspelled word is the same everywhere. */
    private fun nameOf(fix: Fix, text: String): String {
        val old = text.substring(fix.start, fix.end)
        return if (fix.kind == FixKind.SPELLING) old.lowercase() else "${text.substring(0, fix.start).takeLast(CONTEXT)}|$old|${fix.choices[0]}"
    }

    /** The user is in another text field now, and can have learned words in the meantime. */
    fun startField() {
        cancel()
        kept.clear()
        worker.execute(known::clear)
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
        const val SUGGESTIONS = 4

        /** How much text before and after the cursor to check. */
        const val REACH = 5000

        /** How long the parts are, see [partsOf]. Shorter than for the spelling alone, because this takes longer. */
        const val PART = 300
        const val MOST_KNOWN = 100

        /** How much of the text before a mistake tells which one it is. */
        const val CONTEXT = 12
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

/** Splits [text] into parts of up to [length] characters, at the end of a line, a sentence or a word if there is one. */
internal fun partsOf(text: String, length: Int = PART): List<IntRange> {
    val parts = ArrayList<IntRange>()
    var start = 0
    while (text.length - start > length) {
        val part = text.substring(start, start + length)
        val end = listOf(part.lastIndexOf('\n'), part.lastIndexOf(". ") + 1, part.lastIndexOf(' ')).firstOrNull { it > 0 }
        val taken = if (end == null) length else end + 1
        parts += start until start + taken
        start += taken
    }
    if (start < text.length) parts += start until text.length
    return parts
}
