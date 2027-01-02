// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.core.graphics.ColorUtils
import kotlin.reflect.KMutableProperty0

/** Gives Flickwort's own screens the colors of the keyboard. */
@Composable
fun FlickwortTheme(palette: Palette, isDark: Boolean, content: @Composable () -> Unit) {
    val background = Color(palette.background)
    // large cards in the color of the keys would be too bright on a dark screen
    val card = Color(if (isDark) ColorUtils.blendARGB(palette.background, palette.key, DARK_CARD) else palette.key)
    val filled = Color(if (isDark) palette.key else palette.functionKey)
    val text = Color(palette.text)
    val faint = Color(palette.faint)
    val accent = Color(palette.accentText)
    // some accents are too bright to be text, and need another color on top than the one that is used instead of them
    val onAccent = Color(if (palette.accentText == palette.accent) palette.onAccent else palette.key)
    val base = if (isDark) darkColorScheme() else lightColorScheme()
    MaterialTheme(
        // every color that is left out here would be Material's purple
        base.copy(
            primary = accent,
            onPrimary = onAccent,
            primaryContainer = filled,
            onPrimaryContainer = if (isDark) text else Color(palette.functionText),
            secondary = accent,
            onSecondary = onAccent,
            secondaryContainer = Color(palette.pressed),
            onSecondaryContainer = text,
            tertiary = accent,
            onTertiary = onAccent,
            background = background,
            onBackground = text,
            surface = background,
            onSurface = text,
            onSurfaceVariant = faint,
            surfaceTint = accent,
            surfaceContainerLowest = background,
            surfaceContainerLow = card,
            surfaceContainer = card,
            surfaceContainerHigh = card,
            surfaceContainerHighest = card,
            outline = faint,
            outlineVariant = Color(palette.pressed),
        ),
        content = content,
    )
}

/**
 * A screen of settings that scrolls.
 *
 * @param pinned stays visible while the rest scrolls: above it, or next to it if there is more room there. On a low screen
 *   it scrolls along. While the user tries the keyboard, it makes room for that
 * @param canTry whether there is a button that opens a place to type, which stays visible too, so that the user can change a
 *   setting and feel the difference right away
 */
@OptIn(ExperimentalLayoutApi::class) // to know whether the keyboard is open
@Composable
fun SettingsPage(
    title: String,
    onBack: (() -> Unit)?,
    pinned: (@Composable () -> Unit)? = null,
    canTry: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    var isTrying by rememberSaveable { mutableStateOf(false) }
    var opensKeyboard by remember { mutableStateOf(false) } // not when the page comes back
    // not the room that the keyboard leaves, because the page would be built anew when it opens, which closes it
    val screen = LocalConfiguration.current
    val isWide = screen.screenWidthDp > screen.screenHeightDp && screen.screenWidthDp >= 600
    val isLow = screen.screenHeightDp < LEAST_FOR_PINNED // what stays in place would leave no room for the rest
    val shownPinned = pinned.takeIf { !(canTry && isTrying && WindowInsets.isImeVisible) }
    val top = @Composable {
        PageTitle(title, onBack) {
            if (canTry && !isTrying) {
                IconButton(onClick = {
                    isTrying = true
                    opensKeyboard = true
                }) { Icon(painterResource(R.drawable.ic_keyboard), stringResource(R.string.try_label)) }
            }
        }
        if (canTry && isTrying) {
            Box(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp)) { TryIt(opensKeyboard) { isTrying = false } }
        }
    }
    Box(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.TopCenter) {
        if (pinned != null && isWide) {
            Row {
                Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState())) {
                    top()
                    if (shownPinned != null) Box(Modifier.padding(horizontal = 16.dp)) { shownPinned() }
                }
                PageContent(Modifier.weight(1f), content)
            }
        } else {
            Column(Modifier.widthIn(max = 640.dp)) {
                top()
                if (shownPinned != null && !isLow) Box(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 4.dp)) { shownPinned() }
                PageContent(Modifier) {
                    if (shownPinned != null && isLow) shownPinned()
                    content()
                }
            }
        }
    }
}

/** @param action a button at the other end */
@Composable
fun PageTitle(title: String, onBack: (() -> Unit)?, action: @Composable () -> Unit = {}) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(start = if (onBack == null) 24.dp else 8.dp, end = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onBack != null) {
            IconButton(onClick = onBack) { Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back)) }
        }
        val style = if (onBack == null) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.titleLarge
        Text(title, Modifier.weight(1f).semantics { heading() }, style = style)
        action()
    }
}

@Composable
private fun PageContent(modifier: Modifier, content: @Composable ColumnScope.() -> Unit) = Column(
    modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 16.dp, top = 8.dp, end = 16.dp, bottom = 32.dp),
    verticalArrangement = Arrangement.spacedBy(20.dp),
    content = content,
)

/** Settings that belong together, on a card. */
@Composable
fun Group(title: String? = null, content: @Composable ColumnScope.() -> Unit) = Column(Modifier.sought(title)) {
    if (title != null) {
        Text(
            title,
            Modifier.padding(start = 8.dp, bottom = 8.dp).semantics { heading() },
            color = MaterialTheme.colorScheme.primary,
            style = MaterialTheme.typography.titleSmall,
        )
    }
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = CARD) {
        Column(Modifier.fillMaxWidth().padding(vertical = 4.dp), content = content)
    }
}

/** The text of a row, with more about it in smaller letters below. */
@Composable
fun RowText(title: String, detail: String?, modifier: Modifier = Modifier) = Column(modifier) {
    Text(title, style = MaterialTheme.typography.bodyLarge)
    if (detail != null) {
        Text(detail, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
    }
}

/** A row that leads to another screen. */
@Composable
fun LinkRow(title: String, detail: String? = null, @DrawableRes icon: Int? = null, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().sought(title).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) RowIcon(icon)
        RowText(title, detail, Modifier.weight(1f))
        // very large text needs the room more
        if (LocalDensity.current.fontScale < 1.5f) Icon(painterResource(R.drawable.ic_open), null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
fun RowIcon(@DrawableRes icon: Int) = RowPicture { Icon(painterResource(icon), null, tint = MaterialTheme.colorScheme.onPrimaryContainer) }

/** A small picture at the start of a row. */
@Composable
fun RowPicture(picture: @Composable () -> Unit) = Box(
    Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.primaryContainer),
    contentAlignment = Alignment.Center,
) { picture() }

@Composable
fun SwitchRow(
    title: String,
    checked: Boolean,
    detail: String? = null,
    enabled: Boolean = true,
    @DrawableRes icon: Int? = null,
    onChange: (Boolean) -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .sought(title)
            .toggleable(checked, enabled, Role.Switch, onValueChange = onChange)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) RowIcon(icon)
        RowText(title, detail, Modifier.weight(1f))
        val colors = MaterialTheme.colorScheme
        Switch(
            checked,
            onCheckedChange = null,
            enabled = enabled,
            // one that can't be turned off still has to look turned on
            colors = SwitchDefaults.colors(
                disabledCheckedTrackColor = colors.primary.copy(alpha = 0.45f),
                disabledCheckedThumbColor = colors.surfaceContainer,
            ),
        )
    }
}

/** A switch for a [setting] that nothing else on the page depends on. */
@Composable
fun SettingSwitch(@StringRes title: Int, @StringRes detail: Int, setting: KMutableProperty0<Boolean>) {
    var isOn by remember { mutableStateOf(setting.get()) }
    SwitchRow(stringResource(title), isOn, stringResource(detail)) {
        isOn = it
        setting.set(it)
    }
}

/** One of a few [options], all visible: next to each other, or below each other if their names are too long for that. */
@Composable
fun <T> Segments(options: List<T>, selected: T, name: @Composable (T) -> String, onSelect: (T) -> Unit) {
    val names = options.map { name(it) }
    val measurer = rememberTextMeasurer()
    val style = MaterialTheme.typography.labelLarge
    BoxWithConstraints {
        val room = with(LocalDensity.current) { (maxWidth / options.size - SEGMENT_PADDING * 2).roundToPx() }.coerceAtLeast(1)
        val fits = remember(names, room, style) {
            names.all { text ->
                // no word may be cut in two
                text.split(' ').all { measurer.measure(it, style).size.width <= room } &&
                    measurer.measure(text, style, constraints = Constraints(maxWidth = room)).lineCount <= 2
            }
        }
        if (fits) {
            // all as high as the one with the longest name
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                options.forEachIndexed { index, option ->
                    SegmentedButton(
                        selected = option == selected,
                        onClick = { onSelect(option) },
                        shape = SegmentedButtonDefaults.itemShape(index, options.size),
                        modifier = Modifier.fillMaxHeight(),
                        icon = {},
                    ) { Text(names[index], textAlign = TextAlign.Center) }
                }
            }
        } else {
            Column(Modifier.fillMaxWidth().selectableGroup()) {
                options.forEachIndexed { index, option ->
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(option == selected, role = Role.RadioButton) { onSelect(option) },
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(option == selected, onClick = null)
                        Text(names[index], style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        }
    }
}

/** Text that explains the settings above it. */
@Composable
fun Note(text: String) = Text(
    text,
    Modifier.padding(horizontal = 8.dp),
    color = MaterialTheme.colorScheme.onSurfaceVariant,
    style = MaterialTheme.typography.bodyMedium,
)

/** A place to type, which [opens][opensKeyboard] the keyboard at once. It has a button to close it if there is an [onClose]. */
@Composable
fun TryIt(opensKeyboard: Boolean = false, onClose: (() -> Unit)? = null) {
    var text by rememberSaveable { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    if (opensKeyboard) LaunchedEffect(Unit) { focus.requestFocus() }
    OutlinedTextField(
        value = text,
        onValueChange = { text = it },
        label = { Text(stringResource(R.string.try_label)) },
        trailingIcon = onClose?.let { { IconButton(it) { Icon(painterResource(R.drawable.ic_remove), stringResource(R.string.say_close)) } } },
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
        minLines = if (onClose == null) 2 else 1,
        maxLines = 3,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth().focusRequester(focus),
    )
}

/** The least height of a screen in dp on which something can stay in place while the rest scrolls. */
private const val LEAST_FOR_PINNED = 560

/** What Material leaves on each side of the text of a segment. */
private val SEGMENT_PADDING = 12.dp
private val CARD = RoundedCornerShape(20.dp)

/** How much a card has of the color of the keys. The rest is the background. */
private const val DARK_CARD = 0.6f
