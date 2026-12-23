// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.tapling.typing

/** A language to type in. */
enum class Language(
    /** Its ISO 639 code, which is also in the name of its word list. */
    val code: String,
    /** What its speakers call it. */
    val ownName: String,
    /** The letter keys, from top to bottom. */
    internal val rows: List<String>,
) {
    ENGLISH("en", "English", listOf("qwertyuiop", "asdfghjkl", "zxcvbnm")),
    GERMAN("de", "Deutsch", listOf("qwertzuiopü", "asdfghjklöä", "yxcvbnmß"));

    companion object {
        fun of(code: String) = entries.find { it.code == code }
    }
}

/** The capital of this letter as one character. Kotlin has none for "ß", because it was only added to German in 2017. */
fun Char.toCapital() = if (this == 'ß') 'ẞ' else uppercaseChar()
