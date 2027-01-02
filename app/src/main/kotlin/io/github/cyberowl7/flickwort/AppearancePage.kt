// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import android.graphics.Paint
import android.graphics.RectF
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import io.github.cyberowl7.flickwort.typing.Gestures
import io.github.cyberowl7.flickwort.typing.Key
import io.github.cyberowl7.flickwort.typing.KeyAction
import io.github.cyberowl7.flickwort.typing.KeyboardLayout
import io.github.cyberowl7.flickwort.typing.Page
import io.github.cyberowl7.flickwort.typing.Shift
import kotlin.math.roundToInt

/** How the keyboard looks, with the keyboard itself above to see every change right away. */
@Composable
fun AppearancePage(preferences: Preferences, look: Look, isDark: Boolean, onChange: (Look) -> Unit, onBack: () -> Unit) {
    val screen = WideScreen.of(LocalConfiguration.current)
    var isSplit by remember(screen) { mutableStateOf(preferences.isSplit(screen)) }
    fun split(value: Boolean) {
        preferences.setSplit(screen ?: return, value)
        isSplit = value
    }
    fun moveTo(side: Side) {
        if (side != Side.BOTH) split(false) // it would not show otherwise
        onChange(look.copy(side = side))
    }
    SettingsPage(stringResource(R.string.appearance), onBack, canTry = true, pinned = {
        Preview(preferences, look, isDark, isSplit, onSide = ::moveTo, onSplit = ::split)
    }) {
        Segments(
            Brightness.entries,
            look.brightness,
            name = {
                stringResource(
                    when (it) {
                        Brightness.SYSTEM -> R.string.brightness_system
                        Brightness.LIGHT -> R.string.brightness_light
                        Brightness.DARK -> R.string.brightness_dark
                    },
                )
            },
            onSelect = { onChange(look.copy(brightness = it)) },
        )
        Tiles(
            stringResource(R.string.theme),
            rows = 2,
            KeyboardTheme.available,
            look.theme,
            name = { stringResource(it.title) },
            onSelect = { onChange(look.copy(theme = it)) },
        ) { ThemePicture(look.copy(theme = it), isDark) }
        // a theme with a gradient keeps it
        if (isDark && !look.theme.dark.isGradient) {
            Group {
                SwitchRow(stringResource(R.string.black), look.isBlack, stringResource(R.string.black_detail)) {
                    onChange(look.copy(isBlack = it))
                }
            }
        }
        Tiles(
            stringResource(R.string.shape),
            rows = 1,
            KeyShape.entries,
            look.shape,
            name = { stringResource(it.title) },
            onSelect = { onChange(look.copy(shape = it)) },
        ) { ShapePicture(look.copy(shape = it), isDark) }
        Group(stringResource(R.string.keys)) {
            RowHeightSlider(look.rowHeight) { onChange(look.copy(rowHeight = it)) }
            Column(Modifier.sought(stringResource(R.string.text_size)).padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                RowText(stringResource(R.string.text_size), stringResource(R.string.text_size_detail))
                Segments(TextSize.entries, look.textSize, name = { stringResource(it.title) }) { onChange(look.copy(textSize = it)) }
            }
            SwitchRow(stringResource(R.string.shows_number_row), look.showsNumberRow, stringResource(R.string.shows_number_row_detail)) {
                onChange(look.copy(showsNumberRow = it))
            }
            SwitchRow(stringResource(R.string.shows_held), look.showsHeld, stringResource(R.string.shows_held_detail)) {
                onChange(look.copy(showsHeld = it))
            }
            SwitchRow(stringResource(R.string.shows_popups), look.showsPopups, stringResource(R.string.shows_popups_detail)) {
                onChange(look.copy(showsPopups = it))
            }
            if (Look.CAN_HIDE_BAR) {
                SwitchRow(stringResource(R.string.hides_bar), look.hidesBar, stringResource(R.string.hides_bar_detail)) {
                    onChange(look.copy(hidesBar = it))
                }
            }
        }
        if (screen != null) {
            Group {
                SwitchRow(stringResource(R.string.split), isSplit, stringResource(R.string.split_detail), onChange = ::split)
            }
        }
        Group(stringResource(R.string.side)) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                Segments(
                    listOf(Side.LEFT, Side.BOTH, Side.RIGHT),
                    look.side,
                    name = {
                        stringResource(
                            when (it) {
                                Side.LEFT -> R.string.side_left
                                Side.BOTH -> R.string.side_both
                                Side.RIGHT -> R.string.side_right
                            },
                        )
                    },
                    onSelect = ::moveTo,
                )
                Text(
                    stringResource(R.string.side_detail),
                    Modifier.padding(top = 8.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
        if (look != Look()) {
            TextButton(onClick = { onChange(Look()) }, Modifier.align(Alignment.CenterHorizontally)) {
                Text(stringResource(R.string.reset_look))
            }
        }
    }
}

/** The real keyboard. Its keys react, but type nothing. [onSide] is called by the buttons next to narrow keys, [onSplit] by the one above wide ones. */
@Composable
private fun Preview(
    preferences: Preferences,
    look: Look,
    isDark: Boolean,
    isSplit: Boolean,
    onSide: (Side) -> Unit,
    onSplit: (Boolean) -> Unit,
) {
    val currentOnSide by rememberUpdatedState(onSide)
    val currentOnSplit by rememberUpdatedState(onSplit)
    val description = stringResource(R.string.keyboard_preview)
    AndroidView(
        factory = { context ->
            val listener = PreviewListener({ currentOnSide(it) }, { currentOnSplit(it) })
            KeyboardView(context, listener, isPicture = true).apply {
                listener.view = this
                contentDescription = description
                val language = preferences.language
                setLanguage(preferences.keysFor(language), switches = preferences.languages.size > 1, label = language.ownName)
                vibrates = preferences.vibrate
                clicks = preferences.clicks
                holdTime = preferences.holdTime
                gestures = Gestures(opensNumberPad = preferences.gestures.opensNumberPad)
                suggestions = listOf("the", "teh", "them")
                showsCorrection = true
                canUndo = true
            }
        },
        update = {
            it.setLook(look, isDark)
            it.wantsSplit = isSplit
        },
        modifier = Modifier.fillMaxWidth().clip(PICTURE).border(1.dp, MaterialTheme.colorScheme.outlineVariant, PICTURE),
    )
}

private class PreviewListener(private val moveTo: (Side) -> Unit, private val split: (Boolean) -> Unit) : KeyboardView.Listener {
    lateinit var view: KeyboardView

    override fun onTap(key: Key, x: Float, y: Float, timeMs: Long) {
        val action = key.action
        if (action is KeyAction.GoTo) view.show(action.page)
        if (action == KeyAction.Back) view.show(Page.LETTERS)
        view.shift = if (action == KeyAction.Shift && view.shift == Shift.State.OFF) Shift.State.ONCE else Shift.State.OFF
    }

    override fun onHold(key: Key): Boolean {
        view.show(key.heldPage ?: return false)
        return true
    }

    override fun onPick(suggestion: String) = Unit
    override fun onUndo() = Unit
    override fun onSide(side: Side) = moveTo(side)
    override fun onSplit(isSplit: Boolean) = split(isSplit)
    override fun onLayout(layout: KeyboardLayout) = Unit
}

/** A choice between things that are easier to show than to describe, in a few [rows] that scroll sideways. */
@Composable
private fun <T> Tiles(
    title: String,
    rows: Int,
    options: List<T>,
    selected: T,
    name: @Composable (T) -> String,
    onSelect: (T) -> Unit,
    picture: @Composable (T) -> Unit,
) = Group(title) {
    BoxWithConstraints {
        val columns = options.chunked(rows)
        // half of one more shows that there are others, unless all fit
        val shown = ((maxWidth - TILES_PADDING * 2) / (100.dp * LocalDensity.current.fontScale.coerceIn(1f, 1.5f))).toInt().coerceAtLeast(1) + 0.5f
        val width = if (columns.size <= shown) (maxWidth - TILES_PADDING * 2) / columns.size else (maxWidth - TILES_PADDING) / shown
        val scroll = rememberScrollState()
        val density = LocalDensity.current
        LaunchedEffect(Unit) {
            // begins with the chosen one on the screen
            val column = columns.indexOfFirst { selected in it }
            scroll.scrollTo(with(density) { (width * (column - 1)).roundToPx() }.coerceAtLeast(0))
        }
        Row(Modifier.selectableGroup().horizontalScroll(scroll).padding(horizontal = TILES_PADDING, vertical = 4.dp)) {
            for (column in columns) {
                Column(Modifier.width(width)) {
                    for (option in column) {
                        Tile(name(option), option == selected, { onSelect(option) }, Modifier.fillMaxWidth()) { picture(option) }
                    }
                }
            }
        }
    }
}

@Composable
private fun Tile(name: String, isSelected: Boolean, onSelect: () -> Unit, modifier: Modifier, picture: @Composable () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier.clip(PICTURE).selectable(isSelected, role = Role.RadioButton, onClick = onSelect).padding(4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(1.4f)
                .clip(PICTURE)
                .border(if (isSelected) 2.5.dp else 1.dp, if (isSelected) colors.primary else colors.outlineVariant, PICTURE),
        ) {
            picture()
            if (isSelected) {
                Surface(Modifier.align(Alignment.TopEnd).padding(6.dp).size(20.dp), CircleShape, colors.primary, colors.onPrimary) {
                    Icon(painterResource(R.drawable.ic_check), null, Modifier.padding(3.dp))
                }
            }
        }
        Text(
            name,
            Modifier.padding(top = 6.dp, bottom = 2.dp),
            color = if (isSelected) colors.primary else colors.onSurface,
            textAlign = TextAlign.Center,
            style = MaterialTheme.typography.labelLarge,
        )
    }
}

/** The whole keyboard in small. */
@Composable
private fun ThemePicture(look: Look, isDark: Boolean) {
    val context = LocalContext.current
    val palette = remember(look, isDark) { look.palette(context, isDark) }
    val painter = remember(palette, look.shape) { KeyPainter(palette, look.shape) }
    val words = remember { Paint(Paint.ANTI_ALIAS_FLAG) }
    Canvas(Modifier.fillMaxSize()) {
        val canvas = drawContext.canvas.nativeCanvas
        val unit = size.width / PICTURED_WIDTH
        painter.drawBackground(canvas, size.width, size.height)
        val strip = size.height * 0.2f
        for (index in 0..2) {
            words.color = if (index == 1) palette.accentText else palette.faint
            val x = size.width * (index + 0.5f) / 3
            val halfWidth = size.width * if (index == 1) 0.09f else 0.07f
            val halfHeight = 1.25.dp.toPx()
            canvas.drawRoundRect(x - halfWidth, strip / 2 - halfHeight, x + halfWidth, strip / 2 + halfHeight, halfHeight, halfHeight, words)
        }
        val bounds = RectF()
        val margin = 3.dp.toPx() // keeps the keys out of the round corners
        for (key in KeyboardLayout(Page.LETTERS, size.width - 2 * margin, size.height - strip - margin).keys) {
            bounds.set(key.left + margin, key.top + strip, key.right + margin, key.bottom + strip)
            bounds.inset(KeyPainter.GAP_X * unit, KeyPainter.GAP_Y * unit)
            painter.drawKey(canvas, bounds, key.action.kind, isPressed = false, unit)
        }
    }
}

/** A few keys, large enough to see their shape. */
@Composable
private fun ShapePicture(look: Look, isDark: Boolean) {
    val context = LocalContext.current
    val palette = remember(look, isDark) { look.palette(context, isDark) }
    val painter = remember(palette, look.shape) { KeyPainter(palette, look.shape) }
    val label = remember { Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER } }
    Canvas(Modifier.fillMaxSize()) {
        painter.drawBackground(drawContext.canvas.nativeCanvas, size.width, size.height)
        // two keys above two others
        val width = size.width * 0.4f
        val height = size.height * 0.4f
        val left = (size.width - 2 * width) / 2
        val top = (size.height - 2 * height) / 2
        drawKey(painter, label, "a", KeyKind.LETTER, left, top, width, height)
        drawKey(painter, label, "s", KeyKind.LETTER, left + width, top, width, height)
        drawKey(painter, label, null, KeyKind.SPACE, left, top + height, width, height)
        drawKey(painter, label, null, KeyKind.ENTER, left + width, top + height, width, height)
    }
}

private fun DrawScope.drawKey(
    painter: KeyPainter, label: Paint, text: String?, kind: KeyKind, left: Float, top: Float, width: Float, height: Float,
) {
    val canvas = drawContext.canvas.nativeCanvas
    val bounds = RectF(left, top, left + width, top + height)
    bounds.inset(KeyPainter.GAP_X * density, KeyPainter.GAP_X * density)
    val shift = painter.drawKey(canvas, bounds, kind, isPressed = false, density)
    if (text == null) return
    label.color = painter.labelColor(kind, isPressed = false)
    label.textSize = bounds.height() * 0.6f
    canvas.drawText(text, bounds.centerX(), bounds.centerY() + shift - (label.ascent() + label.descent()) / 2, label)
}

@Composable
private fun RowHeightSlider(rowHeight: Int, onChange: (Int) -> Unit) {
    val heights = Look.ROW_HEIGHTS.toList()
    val title = stringResource(R.string.row_height)
    val percent = stringResource(R.string.percent, (rowHeight * 100f / Look().rowHeight).roundToInt())
    Column(Modifier.sought(title).padding(horizontal = 16.dp, vertical = 10.dp)) {
        Row {
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
            Text(percent, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        }
        Slider(
            value = rowHeight.toFloat(),
            onValueChange = { value -> onChange(heights.minBy { kotlin.math.abs(it - value) }) },
            valueRange = heights.first().toFloat()..heights.last().toFloat(),
            steps = heights.size - 2,
            modifier = Modifier.semantics {
                contentDescription = title
                stateDescription = percent
            },
        )
    }
}

private val PICTURE = RoundedCornerShape(12.dp)
private val TILES_PADDING = 10.dp
private const val PICTURED_WIDTH = 360 // in dp, as wide as many phones
