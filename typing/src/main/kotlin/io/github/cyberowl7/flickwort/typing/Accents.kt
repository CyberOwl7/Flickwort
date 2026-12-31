// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort.typing

import kotlin.math.roundToInt

/**
 * What is behind each letter, for names and words from languages that use the same alphabet. The ones that are most
 * common in English and German texts come first.
 */
internal val ACCENTS = mapOf(
    'a' to "äáàâåãæāą",
    'c' to "çćč",
    'd' to "đð",
    'e' to "éèêëęēě",
    'g' to "ğ",
    'i' to "íîïìıī",
    'l' to "ł",
    'n' to "ñńň",
    'o' to "öóôøòõœōő",
    'r' to "ř",
    's' to "ßšşśș",
    't' to "țþ",
    'u' to "üúûùūůű",
    'y' to "ýÿ",
    'z' to "žżź",
    // the letters that Russian keyboards have no room for
    'е' to "ё",
    'ь' to "ъ",
)

/** The letter without its mark, for each of [ACCENTS]. */
internal val PLAIN = ACCENTS.flatMap { (plain, accents) -> accents.map { it to plain } }.toMap()

/**
 * What a finger can pick while it holds [key]: first what the key types when it is held, then its accents. They are in a
 * row that begins at the key and goes to the side with more room. The finger picks by sliding along that side.
 *
 * @param isCapital whether to offer capitals
 */
class HeldChoices private constructor(layout: KeyboardLayout, key: Key, val chars: List<Char>) {
    private val side = if (key.centerX <= layout.width / 2) 1 else -1

    /** How wide each choice is. They become narrower if there is not enough room, and never need a long way. */
    val width = minOf(
        layout.columnWidth,
        layout.rowHeight * WIDEST,
        (if (side > 0) layout.width - key.centerX else key.centerX) / (chars.size - 0.5f),
    )
    private val start = key.centerX

    /** The choice for a finger that has moved to the right by [distance] since the choices were shown. */
    fun indexAt(distance: Float) = (side * distance / width).roundToInt().coerceIn(chars.indices)

    /** The middle of a choice. */
    fun centerOf(index: Int) = start + side * index * width

    companion object {
        /** In rows of keys. */
        private const val WIDEST = 0.9f

        /** Returns null if there is nothing to choose from. */
        fun of(layout: KeyboardLayout, key: Key, isCapital: Boolean): HeldChoices? {
            if (key.accents.isEmpty()) return null
            val accents = key.accents.map { if (isCapital) capitalOf(it) else it }
            return HeldChoices(layout, key, listOfNotNull(key.held) + accents)
        }

        /** "I" has its own key, so the capital of "ı" is a chance to offer the other Turkish one. */
        private fun capitalOf(accent: Char) = if (accent == 'ı') 'İ' else accent.toCapital()
    }
}
