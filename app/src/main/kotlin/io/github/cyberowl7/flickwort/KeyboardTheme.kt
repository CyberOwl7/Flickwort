// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import android.content.Context
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.annotation.StringRes

/** The colors the user can choose from. Each has a light and a dark side. KeyboardThemeTest checks that all are readable. */
enum class KeyboardTheme(@param:StringRes val title: Int, val light: Palette, val dark: Palette) {
    SAPLING(
        R.string.theme_sapling,
        light = Palette(
            background = rgb(0xECF0ED),
            key = rgb(0xFFFFFF),
            functionKey = rgb(0xD9E1DC),
            pressed = rgb(0xC3D0C8),
            text = rgb(0x18211C),
            faint = rgb(0x5F6C65),
            accent = rgb(0x1F6B4A),
            onAccent = rgb(0xFFFFFF),
        ),
        dark = Palette(
            background = rgb(0x121714),
            key = rgb(0x27302B),
            functionKey = rgb(0x1B221E),
            pressed = rgb(0x3D4A43),
            text = rgb(0xE8EEEA),
            faint = rgb(0x93A199),
            accent = rgb(0x6FCF9F),
            onAccent = rgb(0x0B2A1C),
            popup = rgb(0x3D4A43),
        ),
    ),

    /** The colors that Android makes from the wallpaper. These are only a fallback, see [palette]. */
    PHONE(R.string.theme_phone, light = SAPLING.light, dark = SAPLING.dark),

    INK(
        R.string.theme_ink,
        light = Palette(
            background = rgb(0xFFFFFF),
            key = rgb(0xF0F0F0),
            functionKey = rgb(0xDCDCDC),
            pressed = rgb(0xBDBDBD),
            text = rgb(0x000000),
            faint = rgb(0x595959),
            accent = rgb(0x000000),
            onAccent = rgb(0xFFFFFF),
            popup = rgb(0xFFFFFF),
        ),
        dark = Palette(
            background = rgb(0x000000),
            key = rgb(0x1F1F1F),
            functionKey = rgb(0x111111),
            pressed = rgb(0x4A4A4A),
            text = rgb(0xFFFFFF),
            faint = rgb(0xA6A6A6),
            accent = rgb(0xFFFFFF),
            onAccent = rgb(0x000000),
            popup = rgb(0x4A4A4A),
        ),
    ),
    /** For people who see little: what would be faint elsewhere is almost as strong as the letters here. */
    CONTRAST(
        R.string.theme_contrast,
        light = Palette(
            background = rgb(0xC8C8C8),
            key = rgb(0xFFFFFF),
            functionKey = rgb(0xE4E4E4),
            pressed = rgb(0xFFD84D),
            text = rgb(0x000000),
            faint = rgb(0x262626),
            accent = rgb(0x0000B8),
            onAccent = rgb(0xFFFFFF),
        ),
        dark = Palette(
            background = rgb(0x000000),
            key = rgb(0x3A3A3A),
            functionKey = rgb(0x222222),
            pressed = rgb(0x665800),
            text = rgb(0xFFFFFF),
            faint = rgb(0xE6E6E6),
            accent = rgb(0xFFE600),
            onAccent = rgb(0x000000),
            popup = rgb(0x665800),
        ),
    ),
    SLATE(
        R.string.theme_slate,
        light = Palette(
            background = rgb(0xE9ECF1),
            key = rgb(0xFFFFFF),
            functionKey = rgb(0xD3D9E2),
            pressed = rgb(0xBCC5D2),
            text = rgb(0x171C24),
            faint = rgb(0x5C6675),
            accent = rgb(0x3457A6),
            onAccent = rgb(0xFFFFFF),
        ),
        dark = Palette(
            background = rgb(0x14171C),
            key = rgb(0x2A2F38),
            functionKey = rgb(0x1D2128),
            pressed = rgb(0x434B58),
            text = rgb(0xE9ECF2),
            faint = rgb(0x9AA4B3),
            accent = rgb(0x9DB8F5),
            onAccent = rgb(0x0F2350),
            popup = rgb(0x434B58),
        ),
    ),
    SEA(
        R.string.theme_sea,
        light = Palette(
            background = rgb(0xE2F0F3),
            key = rgb(0xFFFFFF),
            functionKey = rgb(0xC8E0E6),
            pressed = rgb(0xA9CDD6),
            text = rgb(0x0B2229),
            faint = rgb(0x4B6971),
            accent = rgb(0x006879),
            onAccent = rgb(0xFFFFFF),
        ),
        dark = Palette(
            background = rgb(0x08191E),
            key = rgb(0x16323A),
            functionKey = rgb(0x0E242A),
            pressed = rgb(0x2A505B),
            text = rgb(0xE0F2F6),
            faint = rgb(0x88A9B1),
            accent = rgb(0x5CD0E4),
            onAccent = rgb(0x00363F),
            popup = rgb(0x2A505B),
        ),
    ),
    PLUM(
        R.string.theme_plum,
        light = Palette(
            background = rgb(0xF3ECF5),
            key = rgb(0xFFFFFF),
            functionKey = rgb(0xE3D5E8),
            pressed = rgb(0xD0BBD8),
            text = rgb(0x24172A),
            faint = rgb(0x6D5D74),
            accent = rgb(0x7A3A8E),
            onAccent = rgb(0xFFFFFF),
        ),
        dark = Palette(
            background = rgb(0x1A121E),
            key = rgb(0x35273B),
            functionKey = rgb(0x261B2B),
            pressed = rgb(0x533F5C),
            text = rgb(0xF3E9F6),
            faint = rgb(0xAE9BB6),
            accent = rgb(0xDDA4EE),
            onAccent = rgb(0x431253),
            popup = rgb(0x533F5C),
        ),
    ),
    ROSE(
        R.string.theme_rose,
        light = Palette(
            background = rgb(0xFBECEE),
            key = rgb(0xFFFFFF),
            functionKey = rgb(0xF3D5DA),
            pressed = rgb(0xE6B8C0),
            text = rgb(0x2E1418),
            faint = rgb(0x7B5A60),
            accent = rgb(0xB02A4C),
            onAccent = rgb(0xFFFFFF),
        ),
        dark = Palette(
            background = rgb(0x1F1114),
            key = rgb(0x3C252A),
            functionKey = rgb(0x2B191D),
            pressed = rgb(0x5D3C43),
            text = rgb(0xFAE9EB),
            faint = rgb(0xBB9AA0),
            accent = rgb(0xFF9DB0),
            onAccent = rgb(0x5A0A20),
            popup = rgb(0x5D3C43),
        ),
    ),
    CLAY(
        R.string.theme_clay,
        light = Palette(
            background = rgb(0xF5ECE5),
            key = rgb(0xFFFBF8),
            functionKey = rgb(0xE8D5C8),
            pressed = rgb(0xD6BBA9),
            text = rgb(0x2A1A12),
            faint = rgb(0x745D50),
            accent = rgb(0xA4431C),
            onAccent = rgb(0xFFFFFF),
        ),
        dark = Palette(
            background = rgb(0x1C1410),
            key = rgb(0x392A23),
            functionKey = rgb(0x291D18),
            pressed = rgb(0x59443A),
            text = rgb(0xF6EAE3),
            faint = rgb(0xB59D90),
            accent = rgb(0xFFA67C),
            onAccent = rgb(0x551B00),
            popup = rgb(0x59443A),
        ),
    ),
    HONEY(
        R.string.theme_honey,
        light = Palette(
            background = rgb(0xFBF3DC),
            key = rgb(0xFFFEF8),
            functionKey = rgb(0xF0E0B0),
            pressed = rgb(0xDFC984),
            text = rgb(0x2A2005),
            faint = rgb(0x6D5E33),
            accent = rgb(0xF2B705),
            onAccent = rgb(0x2A2005),
            accentText = rgb(0x7A5600),
        ),
        dark = Palette(
            background = rgb(0x1A160A),
            key = rgb(0x352E1A),
            functionKey = rgb(0x272010),
            pressed = rgb(0x544A2C),
            text = rgb(0xF8F0DA),
            faint = rgb(0xB3A784),
            accent = rgb(0xFFCB3D),
            onAccent = rgb(0x3A2A00),
            popup = rgb(0x544A2C),
        ),
    ),
    RETRO(
        R.string.theme_retro,
        light = Palette(
            background = rgb(0xD9D2C3),
            key = rgb(0xF6F1E4),
            functionKey = rgb(0x6B6557),
            pressed = rgb(0xB9B09C),
            text = rgb(0x26231C),
            functionText = rgb(0xFFFBEF),
            faint = rgb(0x575142),
            accent = rgb(0xC23C1C),
            onAccent = rgb(0xFFFFFF),
            accentText = rgb(0x97290F),
        ),
        dark = Palette(
            background = rgb(0x1D1C19),
            key = rgb(0x3A3832),
            functionKey = rgb(0x5E5744),
            pressed = rgb(0x6F6955),
            text = rgb(0xF5EFDF),
            functionText = rgb(0xFFF6DC),
            faint = rgb(0xB5AE98),
            accent = rgb(0xF4774A),
            onAccent = rgb(0x2B0B00),
            accentText = rgb(0xFF9068),
            popup = rgb(0x5E5744),
        ),
    ),
    DAWN(
        R.string.theme_dawn,
        light = Palette(
            background = rgb(0xFFE3D3),
            backgroundEnd = rgb(0xD6E2F8),
            key = rgb(0xFFFFFF),
            functionKey = rgb(0xF3DDE1),
            pressed = rgb(0xD9C3D0),
            text = rgb(0x2B1B2A),
            faint = rgb(0x685363),
            accent = rgb(0xAA3B52),
            onAccent = rgb(0xFFFFFF),
        ),
        dark = Palette(
            background = rgb(0x37183A),
            backgroundEnd = rgb(0x0B1A36),
            key = rgb(0x44395C),
            functionKey = rgb(0x2E2849),
            pressed = rgb(0x62577F),
            text = rgb(0xF5EDF7),
            faint = rgb(0xBBAFC9),
            accent = rgb(0xFFB08A),
            onAccent = rgb(0x4A1B05),
            popup = rgb(0x62577F),
        ),
    ),
    LAGOON(
        R.string.theme_lagoon,
        light = Palette(
            background = rgb(0xD8F5E2),
            backgroundEnd = rgb(0xC9E1FB),
            key = rgb(0xFFFFFF),
            functionKey = rgb(0xC4E5E8),
            pressed = rgb(0xA3CDD2),
            text = rgb(0x0C2228),
            faint = rgb(0x41616A),
            accent = rgb(0x0B6469),
            onAccent = rgb(0xFFFFFF),
        ),
        dark = Palette(
            background = rgb(0x052E27),
            backgroundEnd = rgb(0x0B1838),
            key = rgb(0x1C404C),
            functionKey = rgb(0x12303D),
            pressed = rgb(0x345E6D),
            text = rgb(0xE2F5F3),
            faint = rgb(0x97B7BC),
            accent = rgb(0x5FE0C0),
            onAccent = rgb(0x003829),
            popup = rgb(0x345E6D),
        ),
    );

    fun palette(context: Context, isDark: Boolean) = when {
        this == PHONE && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> phonePalette(context, isDark)
        isDark -> dark
        else -> light
    }

    companion object {
        /** The themes that work on this phone. */
        val available get() = entries.filter { it != PHONE || Build.VERSION.SDK_INT >= Build.VERSION_CODES.S }
    }
}

private fun rgb(color: Int) = 0xFF000000.toInt() or color

// Android makes each group of colors in the same steps of brightness, so these are readable with every wallpaper.
@RequiresApi(Build.VERSION_CODES.S)
private fun phonePalette(context: Context, isDark: Boolean) = if (isDark) {
    Palette(
        background = context.getColor(android.R.color.system_neutral1_900),
        key = context.getColor(android.R.color.system_neutral2_700),
        functionKey = context.getColor(android.R.color.system_neutral2_800),
        pressed = context.getColor(android.R.color.system_accent2_600),
        text = context.getColor(android.R.color.system_neutral1_50),
        faint = context.getColor(android.R.color.system_neutral2_200),
        accent = context.getColor(android.R.color.system_accent1_200),
        onAccent = context.getColor(android.R.color.system_accent1_800),
        popup = context.getColor(android.R.color.system_accent2_600),
    )
} else {
    Palette(
        background = context.getColor(android.R.color.system_neutral1_50),
        key = context.getColor(android.R.color.system_neutral1_0),
        functionKey = context.getColor(android.R.color.system_accent2_100),
        pressed = context.getColor(android.R.color.system_accent2_200),
        text = context.getColor(android.R.color.system_neutral1_900),
        faint = context.getColor(android.R.color.system_neutral2_600),
        accent = context.getColor(android.R.color.system_accent1_600),
        onAccent = context.getColor(android.R.color.system_accent1_0),
    )
}
