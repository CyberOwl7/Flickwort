// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort.typing

/** An emoji and its skin tones from light to dark, if it has them. */
class Emoji(private val variants: List<String>) {
    val hasTones get() = variants.size > 1

    /** The emoji in skin tone [tone], from 1 to [TONES]. 0 is the yellow one. */
    fun inTone(tone: Int) = variants.getOrElse(tone) { variants.first() }

    /** Whether it is one of [others] in any skin tone. */
    fun isIn(others: Set<String>) = variants.any(others::contains)

    companion object {
        const val TONES = 5
    }
}

/** Emojis that belong together. */
class EmojiGroup(val emojis: List<Emoji>)

/** Reads emojis.txt, which tools/build_emojis.py writes, and leaves out what the phone [canShow] not. */
fun readEmojis(lines: Sequence<String>, canShow: (String) -> Boolean): List<EmojiGroup> {
    val groups = mutableListOf<MutableList<Emoji>>()
    for (line in lines) {
        if (line.startsWith("# ")) {
            groups += mutableListOf<Emoji>()
            continue
        }
        val variants = line.split(' ')
        if (!canShow(variants.first())) continue
        // all tones of an emoji are added to phones together
        val hasTones = variants.size > 1 && canShow(variants[1])
        groups.last() += Emoji(if (hasTones) variants else variants.take(1))
    }
    return groups.map(::EmojiGroup)
}

/** The emojis that were used last, the latest first. */
class RecentEmojis(stored: String) {
    var all = stored.split(' ').filter { it.isNotEmpty() }
        private set

    fun use(emoji: String) {
        all = (listOf(emoji) + (all - emoji)).take(MOST)
    }

    /** What to store. */
    override fun toString() = all.joinToString(" ")

    private companion object {
        const val MOST = 27
    }
}
