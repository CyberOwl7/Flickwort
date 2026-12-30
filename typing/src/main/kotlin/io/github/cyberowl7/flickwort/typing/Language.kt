// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort.typing

import java.lang.Character.UnicodeScript

/** A language to type in. */
enum class Language(
    /** Its ISO 639 code, which is also in the name of its word list. */
    val code: String,
    /** What its speakers call it. */
    val ownName: String,
    /** The letter keys, from top to bottom. */
    internal val rows: List<String>,
    /** What the letter keys type when they are held, mostly in the places of the symbols page. */
    internal val held: List<String>,
    /** The same for the first row while there is a row of digits above it. */
    internal val heldBelowDigits: String,
) {
    ENGLISH("en", "English", listOf("qwertyuiop", "asdfghjkl", "zxcvbnm"), listOf("1234567890", "@#$%&-+()", "*\"':;!?"), "~\\|=[]<>{}"),
    GERMAN(
        "de", "Deutsch",
        listOf("qwertzuiopü", "asdfghjklöä", "yxcvbnmß"),
        listOf("1234567890€", "@#$%&-+()/=", "*\"':;!?§"),
        "~\\|_[]<>{}€",
    ),
    DUTCH("nl", "Nederlands", listOf("qwertyuiop", "asdfghjkl", "zxcvbnm"), listOf("1234567890", "@#€%&-+()", "*\"':;!?"), "~\\|=[]<>{}"),
    SPANISH(
        "es", "Español",
        listOf("qwertyuiop", "asdfghjklñ", "zxcvbnm"),
        listOf("1234567890", "@#$%&-+()/", "*\"':;!?"),
        "~\\|=[]<>{}",
    ),
    RUSSIAN(
        "ru", "Русский",
        listOf("йцукенгшщзх", "фывапролджэ", "ячсмитьбю"),
        listOf("1234567890₽", "@#$%&-+()/=", "*\"':;!?«»"),
        "~\\|_[]<>{}₽",
    );

    private val alphabet get() = UnicodeScript.of(rows[0][0].code)

    /** Whether [other] is written with the same letters, so that its words can be typed on these keys, if need be without accents. */
    fun sharesLettersWith(other: Language) = alphabet == other.alphabet

    companion object {
        fun of(code: String) = entries.find { it.code == code }
    }
}

/** The capital of this letter as one character. Kotlin has none for "ß", because it was only added to German in 2017. */
fun Char.toCapital() = if (this == 'ß') 'ẞ' else uppercaseChar()
