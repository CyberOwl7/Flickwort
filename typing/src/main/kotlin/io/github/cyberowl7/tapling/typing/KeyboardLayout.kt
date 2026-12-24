// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.tapling.typing

enum class Page { LETTERS, SYMBOLS, MORE_SYMBOLS, NUMBER, PHONE, DATE_TIME }

/** What a key does when it is tapped. */
sealed interface KeyAction {
    data class Type(val char: Char) : KeyAction
    data class GoTo(val page: Page) : KeyAction
    data object Shift : KeyAction
    data object Backspace : KeyAction
    data object Space : KeyAction
    data object Enter : KeyAction
}

/** A key and its place on the keyboard, in the unit that [KeyboardLayout] was made with. */
data class Key(
    val action: KeyAction,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    /** Typed when the key is held. Shown small in its corner. */
    val held: Char? = null,
) {
    val centerX get() = (left + right) / 2
    val centerY get() = (top + bottom) / 2

    /** The letter this key types, or null if it is not a letter key. */
    val letter get() = (action as? KeyAction.Type)?.char?.takeIf { it.isLetter() }
}

/** The four rows of keys of one [page], filling [width] times [height]. */
class KeyboardLayout(val page: Page, val width: Float, val height: Float, leftOfSpace: Char = ',') {
    val rowHeight = height / ROWS
    val columnWidth = width / if (page in PADS) PAD_COLUMNS else COLUMNS
    private val rows: List<List<Key>> = specs(page, leftOfSpace).mapIndexed(::placeRow)
    val keys: List<Key> = rows.flatten()

    /** Returns the key for a tap at [x], [y]. There are no gaps: every point belongs to the closest key in its row. */
    fun keyAt(x: Float, y: Float): Key {
        val row = rows[(y / rowHeight).toInt().coerceIn(0, ROWS - 1)]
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

    private class Spec(val action: KeyAction, val columns: Float = 1f, val held: Char? = null)

    companion object {
        const val ROWS = 4
        private const val COLUMNS = 10
        private const val PAD_COLUMNS = 4
        private val PADS = setOf(Page.NUMBER, Page.PHONE, Page.DATE_TIME)

        private fun specs(page: Page, leftOfSpace: Char): List<List<Spec>> = when (page) {
            Page.LETTERS -> listOf(
                "qwertyuiop".mapIndexed { index, char -> Spec(KeyAction.Type(char), held = "1234567890"[index]) },
                types("asdfghjkl"),
                between(KeyAction.Shift, "zxcvbnm"),
                bottomRow(Page.SYMBOLS, leftOfSpace),
            )
            Page.SYMBOLS -> listOf(
                types("1234567890"),
                types("@#$%&-+()/"),
                between(KeyAction.GoTo(Page.MORE_SYMBOLS), "*\"':;!?"),
                bottomRow(Page.LETTERS, leftOfSpace),
            )
            Page.MORE_SYMBOLS -> listOf(
                types("~`|•√π÷×§∆"),
                types("€£¥¢^°={}_"),
                between(KeyAction.GoTo(Page.SYMBOLS), "\\©®™[]…"),
                bottomRow(Page.LETTERS, leftOfSpace),
            )
            Page.NUMBER -> pad("123-", "456+", "789", ",0.")
            Page.PHONE -> pad("123-", "456+", "789", "*0#")
            Page.DATE_TIME -> pad("123/", "456:", "789", "-0.")
        }

        private fun types(chars: String) = chars.map { Spec(KeyAction.Type(it)) }

        private fun between(first: KeyAction, chars: String) =
            listOf(Spec(first, 1.5f)) + types(chars) + Spec(KeyAction.Backspace, 1.5f)

        private fun bottomRow(other: Page, leftOfSpace: Char) = listOf(
            Spec(KeyAction.GoTo(other), 1.5f),
            Spec(KeyAction.Type(leftOfSpace)),
            Spec(KeyAction.Space, 5f),
            Spec(KeyAction.Type('.')),
            Spec(KeyAction.Enter, 1.5f),
        )

        private fun pad(first: String, second: String, third: String, fourth: String) = listOf(
            types(first),
            types(second),
            types(third) + Spec(KeyAction.Backspace),
            types(fourth) + Spec(KeyAction.Enter),
        )
    }
}
