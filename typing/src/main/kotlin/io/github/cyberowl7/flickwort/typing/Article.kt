// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort.typing

/** What people write for the apostrophe of "'n". */
private const val APOSTROPHES = "'’‘`´"

/**
 * The Afrikaans word for "a" is "'n". It has no capital, so at the start of a sentence the word behind it gets one: "'n Man het
 * gebel." Returns what comes before such a word at the end of [text], without the space behind it, or null if there is none.
 */
fun beforeArticle(text: String): String? {
    val word = text.trimEnd(' ')
    if (word.length < 2 || word.last() !in "nN" || word[word.length - 2] !in APOSTROPHES) return null
    return word.dropLast(2).takeIf { it.isEmpty() || !it.last().isLetterOrDigit() }
}

/** Whether [text] ends with an apostrophe that a word can start with, as in "'n". */
fun startsWithApostrophe(text: String) =
    text.isNotEmpty() && text.last() in APOSTROPHES && (text.length == 1 || text[text.length - 2].isWhitespace())
