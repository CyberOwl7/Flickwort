// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort.typing

enum class Page {
    LETTERS, SYMBOLS, MORE_SYMBOLS, NUMBER, PHONE, DATE_TIME,

    // these have only the last row of keys, below what there is to choose from
    EMOJIS, CLIPBOARD;

    val isPanel get() = this == EMOJIS || this == CLIPBOARD
}

/** What a key does when it is tapped. */
sealed interface KeyAction {
    data class Type(val char: Char) : KeyAction
    data class GoTo(val page: Page) : KeyAction

    /** Leaves the emojis or the clipboard. */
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
) {
    val centerX get() = (left + right) / 2
    val centerY get() = (top + bottom) / 2

    /** The letter this key types, or null if it is not a letter key. */
    val letter get() = (action as? KeyAction.Type)?.char?.takeIf { it.isLetter() }
}

/**
 * The four rows of keys of one [page], filling [width] times [height].
 *
 * @param hasLanguageKey whether there is a key to switch to the next language, for people who type in more than one
 * @param panels the pages without letters that the user can switch between
 */
class KeyboardLayout(
    val page: Page,
    val width: Float,
    val height: Float,
    leftOfSpace: Char = ',',
    val language: Language = Language.ENGLISH,
    hasLanguageKey: Boolean = false,
    private val panels: List<Page> = listOf(Page.EMOJIS, Page.CLIPBOARD),
) {
    val rowHeight = height / ROWS
    private val columns = when (page) {
        in PADS -> PAD_COLUMNS
        Page.LETTERS -> language.rows.maxOf { it.length }
        else -> SYMBOL_COLUMNS
    }
    val columnWidth = width / columns
    private val rows: List<List<Key>> = specs(leftOfSpace, hasLanguageKey).mapIndexed(::placeRow)
    val keys: List<Key> = rows.flatten()

    /** Returns the key for a tap at [x], [y]. There are no gaps: every point belongs to the closest key in its row. */
    fun keyAt(x: Float, y: Float): Key {
        val row = rows[(y / rowHeight).toInt().coerceIn(0, ROWS - 1)].ifEmpty { rows.last() }
        return row.firstOrNull { x < it.right } ?: row.last()
    }

    /** Puts the keys next to each other, in the middle if they don't fill the row. */
    private fun placeRow(index: Int, specs: List<Spec>): List<Key> {
        var left = (width - specs.sumOf { it.columns.toDouble() }.toFloat() * columnWidth) / 2
        return specs.map { spec ->
            val right = left + spec.columns * columnWidth
            Key(spec.action, left, index * rowHeight, right, (index + 1) * rowHeight, spec.held).also { left = right }
        }
    }

    private fun specs(leftOfSpace: Char, hasLanguageKey: Boolean): List<List<Spec>> {
        fun bottomRow(other: Page) = listOfNotNull(
            Spec(KeyAction.GoTo(other), 1.5f),
            Spec(KeyAction.Type(leftOfSpace)),
            if (hasLanguageKey) Spec(KeyAction.NextLanguage) else null,
            Spec(KeyAction.Space, columns - if (hasLanguageKey) 6f else 5f),
            Spec(KeyAction.Type('.')),
            Spec(KeyAction.Enter, 1.5f),
        )
        return when (page) {
            Page.LETTERS -> listOf(
                types(language.rows[0], language.held[0]),
                types(language.rows[1], language.held[1]),
                between(KeyAction.Shift, language.rows[2], language.held[2]),
                bottomRow(Page.SYMBOLS),
            )
            Page.SYMBOLS -> listOf(
                types("1234567890"),
                types("@#$%&-+()/"),
                between(KeyAction.GoTo(Page.MORE_SYMBOLS), "*\"':;!?"),
                bottomRow(Page.LETTERS),
            )
            Page.MORE_SYMBOLS -> listOf(
                types("~`|•√π÷×§∆"),
                types("€£¥¢^°={}_"),
                between(KeyAction.GoTo(Page.SYMBOLS), "\\©®™[]…"),
                bottomRow(Page.LETTERS),
            )
            Page.NUMBER -> pad("123-", "456+", "789", ",0.")
            Page.PHONE -> pad("123-", "456+", "789", "*0#")
            Page.DATE_TIME -> pad("123/", "456:", "789", "-0.")
            Page.EMOJIS, Page.CLIPBOARD -> List(ROWS - 1) { emptyList<Spec>() } + listOf(panelRow())
        }
    }

    private fun panelRow(): List<Spec> {
        val others = if (panels.size > 1) panels.map { Spec(KeyAction.GoTo(it)) } else emptyList()
        return listOf(Spec(KeyAction.Back, 1.5f)) + others +
            Spec(KeyAction.Space, columns - 4.5f - others.size) +
            Spec(KeyAction.Backspace, 1.5f) +
            Spec(KeyAction.Enter, 1.5f)
    }

    private class Spec(val action: KeyAction, val columns: Float = 1f, val held: Char? = null)

    companion object {
        const val ROWS = 4
        private const val SYMBOL_COLUMNS = 10
        private const val PAD_COLUMNS = 4
        private val PADS = setOf(Page.NUMBER, Page.PHONE, Page.DATE_TIME)

        private fun types(chars: String, held: String = "") =
            chars.mapIndexed { index, char -> Spec(KeyAction.Type(char), held = held.getOrNull(index)) }

        private fun between(first: KeyAction, chars: String, held: String = "") =
            listOf(Spec(first, 1.5f)) + types(chars, held) + Spec(KeyAction.Backspace, 1.5f)

        private fun pad(first: String, second: String, third: String, fourth: String) = listOf(
            types(first),
            types(second),
            types(third) + Spec(KeyAction.Backspace),
            types(fourth) + Spec(KeyAction.Enter),
        )
    }
}
