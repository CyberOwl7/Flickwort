// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort.typing

/** Is told how well Flickwort did, as seen from what the user does with its words. */
interface Reporter {
    /** The user finished a word. */
    fun onWord(isGlided: Boolean)

    /** Flickwort changed what the user typed by itself. */
    fun onCorrection()

    /** The user [typed] something, and brought it back after Flickwort had made a [correction] of it. */
    fun onUndone(typed: String, correction: String)

    /**
     * The user changed the word [old] into [new] by hand.
     *
     * @param isGlided whether [old] is what Flickwort made of a glide
     */
    fun onFixed(old: String, new: String, isGlided: Boolean)
}

/** What Flickwort has [shown] in place of what was [typed]. The [words] in that are how the learner is to know them. */
internal class Correction(val typed: String, val shown: String, val words: List<String>)
