// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.tapling

/** The keyboard's colors. */
class Palette(
    val background: Int,
    val key: Int,
    val functionKey: Int,
    val pressed: Int,
    val text: Int,
    val faint: Int,
    val accent: Int,
    val onAccent: Int,
    val popup: Int,
) {
    companion object {
        val LIGHT = Palette(
            background = 0xFFECF0ED.toInt(),
            key = 0xFFFFFFFF.toInt(),
            functionKey = 0xFFD9E1DC.toInt(),
            pressed = 0xFFC3D0C8.toInt(),
            text = 0xFF18211C.toInt(),
            faint = 0xFF66736C.toInt(),
            accent = 0xFF1F6B4A.toInt(),
            onAccent = 0xFFFFFFFF.toInt(),
            popup = 0xFFFFFFFF.toInt(),
        )
        val DARK = Palette(
            background = 0xFF121714.toInt(),
            key = 0xFF27302B.toInt(),
            functionKey = 0xFF1B221E.toInt(),
            pressed = 0xFF3D4A43.toInt(),
            text = 0xFFE8EEEA.toInt(),
            faint = 0xFF93A199.toInt(),
            accent = 0xFF6FCF9F.toInt(),
            onAccent = 0xFF0B2A1C.toInt(),
            popup = 0xFF3D4A43.toInt(),
        )
    }
}
