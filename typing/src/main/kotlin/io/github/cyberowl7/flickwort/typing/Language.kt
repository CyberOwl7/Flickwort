// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort.typing

import java.lang.Character.UnicodeScript

/** A language to type in. */
enum class Language(
    /** Its ISO 639 code, which is also in the name of its word list. Those that are only for fun have none and get a name. */
    val code: String,
    /** What its speakers call it. */
    val ownName: String,
    /** The letter keys, from top to bottom. */
    internal val rows: List<String>,
    /** What the letter keys type when they are held, mostly in the places of the symbols page. */
    internal val held: List<String>,
    /** The same for the first row while there is a row of digits above it. */
    internal val heldBelowDigits: String,
    /** What is made of the words, or null if they stay as they are. Then all words come from [base]. */
    val speech: Speech? = null,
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
    ),
    AFRIKAANS("af", "Afrikaans", ENGLISH.rows, ENGLISH.held, ENGLISH.heldBelowDigits),
    PIRATE("pirate", "Pirate", ENGLISH.rows, ENGLISH.held, ENGLISH.heldBelowDigits, Speech.PIRATE),
    UWU("uwu", "UwU", ENGLISH.rows, ENGLISH.held, ENGLISH.heldBelowDigits, Speech.UWU),
    PIRATE_UWU("pirate_uwu", "Pirate UwU", ENGLISH.rows, ENGLISH.held, ENGLISH.heldBelowDigits, Speech.PIRATE_UWU);

    /** The language whose words and networks this one uses. */
    val base: Language get() = if (speech == null) this else ENGLISH

    private val alphabet get() = UnicodeScript.of(rows[0][0].code)

    /**
     * Whether words of [other] can be typed along with those of this one: it is written with the same letters, if need be
     * without accents. A [speech] changes everything that is typed, so it never goes along with another language.
     */
    fun sharesLettersWith(other: Language) =
        this == other || speech == null && other.speech == null && alphabet == other.alphabet

    /** What people call its keys: the first ones, and the letters with marks if other keys begin the same way. */
    val keysName: String
        get() {
            val first = rows[0].take(FIRST_KEYS)
            val marked = rows.joinToString("").filter { it in PLAIN }.map { it.toCapital() }.joinToString("")
            val isShared = withOwnKeys.any { it.rows != rows && it.rows[0].startsWith(first) }
            return first.uppercase() + if (isShared && marked.isNotEmpty()) " + $marked" else ""
        }

    /** Whether it can be typed on the keys of [other]: each of its letters is there, or at least the one without its mark. */
    fun fitsOn(other: Language): Boolean {
        val keys = other.rows.joinToString("")
        return rows.all { row -> row.all { it in keys || PLAIN[it].let { plain -> plain != null && plain in keys } } }
    }

    companion object {
        private const val FIRST_KEYS = 6

        /** The languages whose keys differ, each kind of keys once. */
        val withOwnKeys = entries.distinctBy { it.rows }

        fun of(code: String) = entries.find { it.code == code }
    }
}

/** The capital of this letter as one character. Kotlin has none for "ß", because it was only added to German in 2017. */
fun Char.toCapital() = if (this == 'ß') 'ẞ' else uppercaseChar()
