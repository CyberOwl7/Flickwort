// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort.typing

/**
 * Remembers which part of a text was put there as a translation, so that only what comes after it is translated next. The
 * text can be changed anywhere in the meantime.
 */
class DoneText {
    private var seen = ""
    private var end = 0

    /** What the text was before the last translation, and where the rest of it began. Undo can bring it back. */
    private var before: Pair<String, Int>? = null

    /** The text is [text] now. Returns where the part begins that is not done. */
    fun follow(text: String): Int {
        val before = before
        when {
            text.isBlank() -> reset() // it was sent
            text == before?.first -> end = before.second
            text != seen -> move(text)
        }
        seen = text
        return end
    }

    private fun move(text: String) {
        val start = seen.commonPrefixWith(text).length
        if (start >= end) return
        val rest = seen.drop(start).commonSuffixWith(text.drop(start)).length
        val changed = seen.length - rest
        end = when {
            // what was changed can go on behind the end, and then nobody knows what belongs to what
            end < changed -> start
            // most of it was replaced, so this is another text that only happens to begin or end like it
            (start + end - changed) * 2 < end && text.length - rest > start -> 0
            else -> end + text.length - seen.length
        }
    }

    /** A translation ends at [end] in [text] now, which was [old] before. */
    fun use(old: String, text: String, end: Int) {
        before = old to follow(old)
        seen = text
        this.end = end
    }

    fun reset() {
        seen = ""
        end = 0
        before = null
    }
}
