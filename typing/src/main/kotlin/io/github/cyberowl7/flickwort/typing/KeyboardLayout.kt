// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort.typing

import kotlin.math.max
import kotlin.math.min

enum class Page {
    LETTERS, SYMBOLS, MORE_SYMBOLS,

    /** Large digits with what often goes with them, for a text field that takes any text. */
    NUMBER_PAD,

    // For text fields that ask for these. Apps and websites often ask for the wrong one, so all of them have a period, a
    // comma and a way to the letters.
    NUMBER, PIN, PHONE, DATE_TIME,

    // these have only the last row of keys, below what there is to choose from
    EMOJIS, CLIPBOARD,

    /** What to fix in the text. */
    CHECK,

    /** The text in another language. */
    TRANSLATE,

    /** Large keys to move the cursor, select, copy and paste. This has no other keys at all. */
    EDIT;

    val isPanel get() = this == EMOJIS || this == CLIPBOARD || this == CHECK || this == TRANSLATE || this == EDIT

    /** Whether this has large digits instead of letters or symbols. */
    val isPad get() = this == NUMBER_PAD || this == NUMBER || this == PIN || this == PHONE || this == DATE_TIME

    /** Whether there can be a row of digits above the other keys. The remaining pages have large digits or none. */
    internal val takesNumberRow get() = this == LETTERS || this == SYMBOLS || this == MORE_SYMBOLS

    /** Whether this can be in two halves. The large keys of the pads and what the panels show need the whole width. */
    val canBeSplit get() = this == LETTERS || this == SYMBOLS || this == MORE_SYMBOLS
}

/** What a key does when it is tapped. */
sealed interface KeyAction {
    data class Type(val char: Char) : KeyAction
    data class GoTo(val page: Page) : KeyAction

    /** Leaves the emojis, the clipboard or the number pad. */
    data object Back : KeyAction
    data object Shift : KeyAction
    data object Backspace : KeyAction
    data object Space : KeyAction
    data object Enter : KeyAction
    data object NextLanguage : KeyAction
}

/** A key and its place on the keyboard, in the unit that [KeyboardLayout] was made with. */
data class Key(
    val action: KeyAction,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    /** Typed when the key is held or flicked down. Shown small in its corner. */
    val held: Char? = null,
    /** Opened when the key is held or a finger slides up from it. */
    val heldPage: Page? = null,
    /** Forms of this letter that have no key of their own. They can be picked while the key is held. */
    val accents: String = "",
) {
    val centerX get() = (left + right) / 2
    val centerY get() = (top + bottom) / 2

    /** The letter this key types, or null if it is not a letter key. */
    val letter get() = (action as? KeyAction.Type)?.char?.takeIf { it.isLetter() }
}

/** How to put the keys into two halves: with columns of up to [widestColumn], and at least [leastGap] between the halves. */
data class Split(val widestColumn: Float, val leastGap: Float)

/**
 * The rows of keys of one [page], filling [width] times [height].
 *
 * @param hasLanguageKey whether there is a key to switch to the next language, for people who type in more than one
 * @param hasNumberRow whether there is a row of digits above the letters and symbols
 * @param panels the pages that the user can switch between to insert something
 * @param hasOpeningMarks whether the keys with "?" and "!" also have the marks that Spanish sentences start with
 * @param split how to put the keys into two halves, for the thumbs of both hands on a wide screen, or null if they stay
 * together. A letter in the middle is then on both. Whoever wants to know what the places of taps say about the letters
 * has to use those in [joined].
 */
class KeyboardLayout(
    val page: Page,
    val width: Float,
    val height: Float,
    private val leftOfSpace: Char = ',',
    val language: Language = Language.ENGLISH,
    private val hasLanguageKey: Boolean = false,
    private val panels: List<Page> = listOf(Page.EMOJIS, Page.CLIPBOARD),
    private val hasNumberRow: Boolean = false,
    private val hasOpeningMarks: Boolean = language == Language.SPANISH,
    split: Split? = null,
) {
    /** The height of every row but the one with the digits, which is lower. */
    val rowHeight = height / if (page.isPad) ROWS.toFloat() else rows(hasNumberRow)

    /** Where the last row begins, and what is above it on the pages without other keys ends. */
    val lastRowTop = if (page == Page.EDIT) height else height - rowHeight
    private val numberRowHeight = if (hasNumberRow && page.takesNumberRow) rowHeight * NUMBER_ROW else 0f
    private val columns = when (page) {
        Page.PIN -> PIN_COLUMNS
        Page.LETTERS -> language.rows.maxOf { it.length }
        else -> if (page.isPad) PAD_COLUMNS else SYMBOL_COLUMNS
    }
    private val split = split?.takeIf { page.canBeSplit }

    /** Each half has room for half a column more than its share, for the letters that are on both. */
    val columnWidth = if (this.split == null) width / columns else min(this.split.widestColumn, (width - this.split.leastGap) / (columns + 1))

    /** How much further to the right the keys of the right half are than they would be without a gap, or 0. */
    private val shift = if (this.split == null) 0f else width - columns * columnWidth
    val isSplit get() = split != null

    /** The width of each half, if there are two. */
    val halfWidth get() = columnWidth * (columns + 1) / 2
    private val rowCount = if (numberRowHeight > 0) ROWS + 1 else ROWS
    private val rows: List<List<Key>> = specs(leftOfSpace, hasLanguageKey).mapIndexed(::placeRow)
    val keys: List<Key> = rows.flatten()

    /** The same keys without the gap, each of them once. */
    val joined: KeyboardLayout by lazy {
        if (!isSplit) return@lazy this
        KeyboardLayout(page, columns * columnWidth, height, leftOfSpace, language, hasLanguageKey, panels, hasNumberRow, hasOpeningMarks)
    }

    /** Returns the key for a tap at [x], [y], if this page has keys. There are no gaps: every point belongs to the closest key in its row. */
    fun keyAt(x: Float, y: Float): Key {
        val row = rowAt(y)
        val index = row.indexOfFirst { x < it.right }
        val key = row.getOrNull(index) ?: return row.last()
        val before = row.getOrNull(index - 1) ?: return key
        return if (x - before.right < key.left - x) before else key
    }

    private fun rowAt(y: Float) = rows.firstOrNull { row -> row.isNotEmpty() && y < row.first().bottom } ?: rows.last()

    /** Whether [x], [y] is between the halves, and not only a little beside one. Nothing there was meant for a key. */
    fun isInGap(x: Float, y: Float): Boolean {
        if (!isSplit) return false
        val key = keyAt(x, y)
        val slack = columnWidth / 2
        return if (isOnRight(key)) x < key.left - slack else x > key.right + slack
    }

    /**
     * Returns where [x] is on the [joined] keys. What is a little beside a half counts as its edge, so that it is not taken
     * for a key of the other one.
     */
    fun join(x: Float, y: Float): Float {
        if (!isSplit) return x
        val key = keyAt(x, y)
        return if (isOnRight(key)) x.coerceAtLeast(key.left) - shift else x.coerceAtMost(key.right)
    }

    /** Returns [key] in its place on the [joined] keys. */
    fun join(key: Key): Key = if (isSplit) joined.keys.first { it.action == key.action } else key

    /** Whether the closest key to [x], [y] is on the right half. */
    internal fun isOnRight(x: Float, y: Float) = isOnRight(keyAt(x, y))

    private fun isOnRight(key: Key) = key.centerX > width / 2

    /** Puts the keys next to each other, in the middle if they don't fill the row. */
    private fun placeRow(index: Int, specs: List<Spec>): List<Key> {
        var left = (width - shift - specs.sumOf { it.columns.toDouble() }.toFloat() * columnWidth) / 2
        val isNumberRow = index == 0 && numberRowHeight > 0
        // counted from below, because a row of digits is an extra one at the top
        val bottom = height - (rowCount - 1 - index) * rowHeight
        val top = bottom - if (isNumberRow) numberRowHeight else rowHeight
        val keys = specs.map { spec ->
            val right = left + spec.columns * columnWidth
            Key(spec.action, left, top, right, bottom, spec.held, spec.heldPage, accentsOf(spec)).also { left = right }
        }
        return if (isSplit) halve(keys) else keys
    }

    /** Moves the right half of a row to the right. A letter in the middle goes into both halves, and so does a part of the space bar. */
    private fun halve(keys: List<Key>): List<Key> {
        val middle = (width - shift) / 2
        val overlap = columnWidth / 2
        val slack = columnWidth / 100 // sums of widths are not exact
        val left = keys.filter { it.left < middle - slack }.map { it.copy(right = min(it.right, middle + overlap)) }
        val right = keys.filter { it.right > middle + slack }
            .map { it.copy(left = max(it.left, middle - overlap) + shift, right = it.right + shift) }
        return left + right
    }

    private fun accentsOf(spec: Spec): String {
        val char = (spec.action as? KeyAction.Type)?.char ?: return ""
        val opening = if (hasOpeningMarks) OPENING_MARKS[if (page == Page.LETTERS) spec.held else char].orEmpty() else ""
        if (page != Page.LETTERS) return opening
        val accents = ACCENTS[char].orEmpty().filter { accent -> language.rows.none { accent in it } }
        val own = when (language) {
            Language.SPANISH -> SPANISH_ACCENTS
            Language.AFRIKAANS -> AFRIKAANS_ACCENTS
            else -> ""
        }
        return opening + own.filter { it in accents } + accents.filter { it !in own }
    }

    private fun specs(leftOfSpace: Char, hasLanguageKey: Boolean): List<List<Spec>> {
        fun bottomRow(other: Page) = listOfNotNull(
            Spec(KeyAction.GoTo(other), 1.5f, heldPage = Page.NUMBER_PAD),
            Spec(KeyAction.Type(leftOfSpace)),
            if (hasLanguageKey) Spec(KeyAction.NextLanguage) else null,
            Spec(KeyAction.Space, columns - if (hasLanguageKey) 6f else 5f),
            Spec(KeyAction.Type('.')),
            Spec(KeyAction.Enter, 1.5f),
        )
        val digits = types(DIGITS)
        return when (page) {
            Page.LETTERS -> listOfNotNull(
                // as wide as the keyboard, also above languages with more letters in a row
                if (hasNumberRow) digits.map { Spec(it.action, columns / DIGITS.length.toFloat()) } else null,
                types(language.rows[0], if (hasNumberRow) language.heldBelowDigits else language.held[0]),
                types(language.rows[1], language.held[1]),
                between(KeyAction.Shift, language.rows[2], language.held[2]),
                bottomRow(Page.SYMBOLS),
            )
            Page.SYMBOLS -> listOfNotNull(
                digits,
                types("@#$%&-+()/"),
                if (hasNumberRow) types("<>[]{}=_€~") else null,
                between(KeyAction.GoTo(Page.MORE_SYMBOLS), "*\"':;!?"),
                bottomRow(Page.LETTERS),
            )
            Page.MORE_SYMBOLS -> listOfNotNull(
                if (hasNumberRow) digits else null,
                types("~`|•√π÷×§∆"),
                types("€£¥¢^°={}_"),
                between(KeyAction.GoTo(Page.SYMBOLS), "\\©®™[]…"),
                bottomRow(Page.LETTERS),
            )
            Page.NUMBER_PAD -> pad(KeyAction.Back, "+-", "()", "/:", "*=", "%€", "#$", '°', '²', ",0.")
            Page.NUMBER -> pad(TO_LETTERS, "+-", "()", "/:", "*=", "%€", "#$", '°', '²', ",0.")
            Page.PHONE -> pad(TO_LETTERS, "+-", "", "()", "", ",.", ";:", '/', null, "*0#")
            Page.DATE_TIME -> pad(TO_LETTERS, "/-", "", ":+", "", "()", "", '\'', null, ",0.")
            // only what a code needs, with the largest keys
            Page.PIN -> listOf(
                types("123-"),
                types("456."),
                types("789") + Spec(KeyAction.Backspace),
                listOf(Spec(TO_LETTERS)) + types("0,") + Spec(KeyAction.Enter),
            )
            Page.EMOJIS, Page.CLIPBOARD, Page.CHECK, Page.TRANSLATE -> List(ROWS - 1) { emptyList<Spec>() } + listOf(panelRow())
            Page.EDIT -> emptyList()
        }
    }

    /** A row with a wide key on each side, which fill what the others leave free. */
    private fun between(first: KeyAction, chars: String, held: String = ""): List<Spec> {
        val side = (columns - chars.length) / 2f
        return listOf(Spec(first, side)) + types(chars, held) + Spec(KeyAction.Backspace, side)
    }

    private fun panelRow(): List<Spec> {
        // what to do with the text is of one kind, and what to put into it of another
        val panels = if (page == Page.CHECK || page == Page.TRANSLATE) listOf(Page.CHECK, Page.TRANSLATE) else panels
        val others = if (panels.size > 1) panels.map { Spec(KeyAction.GoTo(it)) } else emptyList()
        return listOf(Spec(KeyAction.Back, 1.5f)) + others +
            Spec(KeyAction.Space, columns - 4.5f - others.size) +
            Spec(KeyAction.Backspace, 1.5f) +
            Spec(KeyAction.Enter, 1.5f)
    }

    private class Spec(val action: KeyAction, val columns: Float = 1f, val held: Char? = null, val heldPage: Page? = null)

    companion object {
        /** The rows of every page without the one for digits. */
        private const val ROWS = 4

        /** The height of the row of digits, in other rows. It is lower, so that less of the app is covered. */
        private const val NUMBER_ROW = 0.8f
        private const val DIGITS = "1234567890"
        private const val SYMBOL_COLUMNS = 10
        private const val PAD_COLUMNS = 10
        private const val PIN_COLUMNS = 4
        private val TO_LETTERS = KeyAction.GoTo(Page.LETTERS)

        /** How many times as high as a row of letters the keyboard is. */
        fun rows(hasNumberRow: Boolean) = if (hasNumberRow) ROWS + NUMBER_ROW else ROWS.toFloat()

        /** The large keys in the middle of a pad. */
        private fun digits(chars: String) = chars.map { Spec(KeyAction.Type(it), 2f) }

        /** The narrow keys left of them. */
        private fun sides(chars: String, held: String) = types(chars, held).map { Spec(it.action, 1.25f, it.held) }

        private fun types(chars: String, held: String = "") =
            chars.mapIndexed { index, char -> Spec(KeyAction.Type(char), held = held.getOrNull(index)) }

        /** Where Spanish questions and exclamations start, behind the marks that they end with. */
        private val OPENING_MARKS = mapOf('?' to "¿", '!' to "¡")
        const val SPANISH_ACCENTS = "áéíóúü"

        /** The most common ones first. */
        const val AFRIKAANS_ACCENTS = "êëôöïîûüáéíóúè"

        /**
         * The digits, with two narrow keys on the left of each row, and what those keys hold.
         *
         * @param leave what the key in the corner does
         * @param right the key below the space key
         * @param last the large keys in the last row
         */
        private fun pad(
            leave: KeyAction,
            first: String, heldFirst: String,
            second: String, heldSecond: String,
            third: String, heldThird: String,
            right: Char, heldRight: Char?,
            last: String,
        ) = listOf(
            sides(first, heldFirst) + digits("123") + Spec(KeyAction.Backspace, 1.5f),
            sides(second, heldSecond) + digits("456") + Spec(KeyAction.Space, 1.5f),
            sides(third, heldThird) + digits("789") + Spec(KeyAction.Type(right), 1.5f, heldRight),
            listOf(Spec(leave, 2.5f)) + digits(last) + Spec(KeyAction.Enter, 1.5f),
        )
    }
}
