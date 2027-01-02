// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort.typing

import java.text.Normalizer
import kotlin.math.abs
import kotlin.math.min

/**
 * Finds emojis by what they are called.
 *
 * @param groups the emojis that this phone can show
 * @param words the lines of emoji_words_<code>.txt for each language, which tools/build_emoji_words.py writes
 */
class EmojiFinder(groups: List<EmojiGroup>, words: Map<Language, List<String>>) {
    /** All of them, with those that people use a lot first. */
    private val emojis = ArrayList<Emoji>()
    private val lists: Map<Language, WordList>

    init {
        val shown = groups.flatMap { it.emojis }.associateBy { it.inTone(0) }
        val numbers = HashMap<String, Int>()
        lists = words.mapValues { (_, lines) ->
            val names = HashMap<String, MutableSet<Int>>()
            val terms = HashMap<String, MutableSet<Int>>()
            for (line in lines) {
                val (emoji, name, others) = line.split('\t')
                val known = shown[emoji] ?: continue
                val number = numbers.getOrPut(emoji) { emojis += known; emojis.lastIndex }
                names.getOrPut(termsIn(name).joinToString(" "), ::HashSet) += number
                for (term in termsIn(name) + termsIn(others)) terms.getOrPut(term, ::HashSet) += number
            }
            WordList(names.mapValues { it.value.toIntArray() }, terms.map { Term(it.key, it.value.toIntArray()) })
        }
    }

    /** What the emojis are called in one language: whole [names], and single words of these and other names. */
    private class WordList(val names: Map<String, IntArray>, val terms: List<Term>)

    private class Term(val text: String, val emojis: IntArray)

    /**
     * Returns the emojis for [query], best first. The last word can be unfinished, and words can have typos.
     *
     * @param languages the languages that the query can be in, also mixed
     * @param recent emojis that come before others that fit equally well
     */
    fun find(query: String, languages: Collection<Language>, recent: List<String> = emptyList()): List<Emoji> {
        val wanted = termsIn(query)
        val lists = languages.mapNotNull(lists::get)
        if (wanted.isEmpty() || lists.isEmpty()) return emptyList()
        val costs = IntArray(emojis.size)
        val found = IntArray(emojis.size)
        for (term in wanted) {
            for ((number, cost) in costsOf(term, lists).withIndex()) {
                if (cost == NOT_FOUND) continue
                costs[number] += cost
                found[number]++
            }
        }
        val name = wanted.joinToString(" ")
        for (list in lists) list.names[name]?.forEach { costs[it] = WHOLE_NAME }
        // all words if there is such an emoji, or as many as possible
        val most = found.max()
        if (most == 0) return emptyList()
        val lately = recent.toSet()
        return emojis.indices.filter { found[it] == most }
            .sortedWith(compareBy({ costs[it] }, { !emojis[it].isIn(lately) }))
            .take(MOST).map(emojis::get)
    }

    /** How badly each emoji fits [wanted]. */
    private fun costsOf(wanted: String, lists: List<WordList>): IntArray {
        val costs = IntArray(emojis.size) { NOT_FOUND }
        fun search(costOf: (String) -> Int) {
            for (list in lists) for (term in list.terms) {
                val cost = costOf(term.text)
                if (cost < NOT_FOUND) for (number in term.emojis) costs[number] = min(costs[number], cost)
            }
        }
        search { costAsTyped(wanted, it) }
        if (costs.all { it == NOT_FOUND }) Typos(wanted).let { typos -> search(typos::cost) }
        return costs
    }

    private fun costAsTyped(wanted: String, term: String) = when {
        term == wanted -> SAME
        term.startsWith(wanted) -> BEGINNING
        wanted.length >= SHORTEST_PART && wanted in term -> PART // German puts words together
        term.length >= SHORTEST_STEM && wanted.startsWith(term) && wanted.substring(term.length) in ENDINGS -> OTHER_FORM
        else -> NOT_FOUND
    }

    /** Compares [wanted] with other words, where a few letters can be wrong, missing, too many or swapped. */
    private class Typos(private val wanted: String) {
        private val most = when {
            wanted.length < SHORTEST_WITH_TYPO -> 0
            wanted.length < SHORTEST_WITH_TYPOS -> 1
            else -> 2
        }

        /** For the latest letters of the other word: the typos up to each letter of [wanted]. */
        private var rows = Array(3) { IntArray(wanted.length + 1) }

        fun cost(term: String): Int {
            if (most == 0 || term.length < wanted.length - most) return NOT_FOUND
            for (index in 0..wanted.length) rows[0][index] = index
            var fewest = wanted.length
            var whole = wanted.length
            // the user may not have finished the word, so any beginning of it counts
            for (length in 1..min(term.length, wanted.length + most)) {
                whole = addLetter(term, length)
                fewest = min(fewest, whole)
            }
            if (fewest > most) return NOT_FOUND
            val isWhole = whole <= most && abs(term.length - wanted.length) <= most
            return TYPO * fewest + (if (isWhole) 0 else 1) + if (term[0] == wanted[0]) 0 else 1
        }

        /** Returns the typos between [wanted] and the first [length] letters of [term]. */
        private fun addLetter(term: String, length: Int): Int {
            val (last, beforeLast, row) = rows
            row[0] = length
            for (index in 1..wanted.length) {
                val isSame = wanted[index - 1] == term[length - 1]
                row[index] = minOf(last[index] + 1, row[index - 1] + 1, last[index - 1] + if (isSame) 0 else 1)
                val isSwapped = index > 1 && length > 1 && wanted[index - 1] == term[length - 2] && wanted[index - 2] == term[length - 1]
                if (isSwapped) row[index] = min(row[index], beforeLast[index - 2] + 1)
            }
            rows = arrayOf(row, last, beforeLast)
            return row[wanted.length]
        }
    }

    private companion object {
        /** More than anyone scrolls through. */
        const val MOST = 100

        const val WHOLE_NAME = -1
        const val SAME = 0
        const val BEGINNING = 2
        const val OTHER_FORM = 3
        const val PART = 4
        const val TYPO = 6
        const val NOT_FOUND = Int.MAX_VALUE

        const val SHORTEST_PART = 4
        const val SHORTEST_STEM = 3
        const val SHORTEST_WITH_TYPO = 4
        const val SHORTEST_WITH_TYPOS = 8

        /** What can follow a word. */
        val ENDINGS = setOf("s", "es", "e", "n", "en", "er", "ing", "ed", "d", "y", "a", "o", "as", "os", "jie", "tjie", "tjies") +
            setOf("а", "ы", "и", "у", "ю", "е", "я", "ом", "ои", "еи", "ов", "ам", "ах", "ами", "ки", "ка") // "ой" without its mark

        val MARKS = Regex("\\p{Mn}+")
        val GAPS = Regex("[^\\p{L}\\p{N}+#]+")

        /** The words of [text], the same however someone types capitals, umlauts and accents. */
        fun termsIn(text: String): List<String> {
            val plain = Normalizer.normalize(text.lowercase(), Normalizer.Form.NFD).replace(MARKS, "").replace("ß", "ss")
            return plain.split(GAPS).filter { it.isNotEmpty() }
        }
    }
}
