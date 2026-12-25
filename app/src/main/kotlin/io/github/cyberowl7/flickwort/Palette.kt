// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

/** The colors of the keyboard and of Flickwort's own screens, as ARGB. */
data class Palette(
    val background: Int,
    /** Where the background ends at the bottom, if it is a gradient. */
    val backgroundEnd: Int = background,
    val key: Int,
    val functionKey: Int,
    val pressed: Int,
    val text: Int,
    /** For the text on [functionKey]. */
    val functionText: Int = text,
    /** For text that matters less. */
    val faint: Int,
    val accent: Int,
    val onAccent: Int,
    /** The [accent] where it is text on [background] or [key]. */
    val accentText: Int = accent,
    val popup: Int = key,
)
