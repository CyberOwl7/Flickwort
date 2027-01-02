// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import android.graphics.RectF
import androidx.annotation.StringRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import io.github.cyberowl7.flickwort.typing.KeyboardLayout
import io.github.cyberowl7.flickwort.typing.Page
import kotlin.math.abs
import kotlin.math.roundToInt

/** Sizes and spaces that go well together, for a start. */
enum class Fit(
    @param:StringRes val title: Int,
    private val rowHeight: Int,
    private val keyGap: Int,
    private val rowGap: Int,
    private val edge: Int = 0,
    private val lift: Int = 0,
) {
    ORIGINAL(R.string.fit_original, Look().rowHeight, Look().keyGap, Look().rowGap),
    COMPACT(R.string.fit_compact, 50, 3, 4),
    ROOMY(R.string.fit_roomy, 66, 9, 14),
    LARGE(R.string.fit_large, 74, 3, 4),

    /** For thumbs that don't like to bend, and for curved screens. */
    INWARD(R.string.fit_inward, 58, 5, 8, edge = 16, lift = 32);

    fun on(look: Look) = look.copy(rowHeight = rowHeight, keyGap = keyGap, rowGap = rowGap, edge = edge, lift = lift)

    companion object {
        /** The one that [look] has, or null if the user has made their own. */
        fun of(look: Look) = entries.find { it.on(look) == look }
    }
}

/** How large the keys are and how much space is between and around them. */
@Composable
fun SpacingPage(preferences: Preferences, look: Look, isDark: Boolean, onChange: (Look) -> Unit, onBack: () -> Unit) {
    val screen = WideScreen.of(LocalConfiguration.current)
    var isSplit by remember(screen) { mutableStateOf(preferences.isSplit(screen)) }
    SettingsPage(stringResource(R.string.spacing), onBack, canTry = true, pinned = {
        Preview(preferences, look, isDark, isSplit, onSide = { onChange(look.copy(side = it)) }, onSplit = {
            if (screen != null) preferences.setSplit(screen, it)
            isSplit = it
        })
    }) {
        Tiles(
            stringResource(R.string.fits),
            rows = 1,
            Fit.entries,
            Fit.of(look),
            name = { stringResource(it.title) },
            onSelect = { onChange(it.on(look)) },
        ) { FitPicture(it.on(look), isDark) }
        Group(stringResource(R.string.keys)) {
            val percent = stringResource(R.string.percent, (look.rowHeight * 100f / Look().rowHeight).roundToInt())
            SizeSlider(R.string.row_height, null, look.rowHeight, Look.ROW_HEIGHTS, percent) { onChange(look.copy(rowHeight = it)) }
            SizeSlider(R.string.key_gap, null, look.keyGap, Look.KEY_GAPS) { onChange(look.copy(keyGap = it)) }
            SizeSlider(R.string.row_gap, null, look.rowGap, Look.ROW_GAPS) { onChange(look.copy(rowGap = it)) }
        }
        Note(stringResource(R.string.gap_note))
        Group(stringResource(R.string.around_keys)) {
            SizeSlider(R.string.edge, R.string.edge_detail, look.edge, Look.EDGES) { onChange(look.copy(edge = it)) }
            SizeSlider(R.string.lift, R.string.lift_detail, look.lift, Look.LIFTS) { onChange(look.copy(lift = it)) }
        }
    }
}

/** @param shown the [value] as the user sees it */
@Composable
private fun SizeSlider(
    @StringRes title: Int,
    @StringRes detail: Int?,
    value: Int,
    values: IntProgression,
    shown: String = stringResource(R.string.millimeters, value * MM_PER_DP),
    onChange: (Int) -> Unit,
) {
    val name = stringResource(title)
    Column(Modifier.sought(name).padding(horizontal = 16.dp, vertical = 10.dp)) {
        Row {
            RowText(name, detail?.let { stringResource(it) }, Modifier.weight(1f).padding(end = 16.dp))
            Text(shown, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        }
        Slider(
            value = value.toFloat(),
            onValueChange = { new -> values.minBy { abs(it - new) }.let { if (it != value) onChange(it) } },
            valueRange = values.first.toFloat()..values.last.toFloat(),
            steps = values.count() - 2,
            modifier = Modifier.semantics {
                contentDescription = name
                stateDescription = shown
            },
        )
    }
}

/** The keys at the bottom of a screen, as high and as far from its edges as [look] says. */
@Composable
private fun FitPicture(look: Look, isDark: Boolean) {
    val context = LocalContext.current
    val palette = remember(look, isDark) { look.palette(context, isDark) }
    val painter = remember(palette, look) { KeyPainter(palette, look) }
    Canvas(Modifier.fillMaxSize()) {
        val unit = size.width / PICTURED_WIDTH
        val row = look.rowHeight * size.height / PICTURED_HEIGHT
        val edge = look.edge.coerceAtLeast(PICTURE_EDGE) * unit
        val lift = look.lift.coerceAtLeast(PICTURE_EDGE) * unit
        val layout = KeyboardLayout(Page.LETTERS, size.width - 2 * edge, 4 * row)
        val top = size.height - lift - layout.height
        val bounds = RectF()
        translate(top = top - PICTURE_EDGE * unit) {
            painter.drawBackground(drawContext.canvas.nativeCanvas, size.width, size.height)
        }
        for (key in layout.keys) {
            bounds.set(key.left + edge, key.top + top, key.right + edge, key.bottom + top)
            painter.inset(bounds, unit)
            painter.drawKey(drawContext.canvas.nativeCanvas, bounds, key.action.kind, isPressed = false, unit)
        }
    }
}

/** Android counts 160 dp per inch, and most phones come close to that. */
private const val MM_PER_DP = 25.4f / 160

/** In dp. A little less than the picture shows of the width, so that the highest keys fit too. */
private const val PICTURED_HEIGHT = 330

/** Keeps the keys out of the round corners of their picture, in dp. */
private const val PICTURE_EDGE = 9
