// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort.typing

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
    DUTCH("nl", "Nederlands", listOf("qwertyuiop", "asdfghjkl", "zxcvbnm"), listOf("1234567890", "@#€%&-+()", "*\"':;!?"), "~\\|=[]<>{}");

    companion object {
        fun of(code: String) = entries.find { it.code == code }
    }
}

/** The capital of this letter as one character. Kotlin has none for "ß", because it was only added to German in 2017. */
fun Char.toCapital() = if (this == 'ß') 'ẞ' else uppercaseChar()
