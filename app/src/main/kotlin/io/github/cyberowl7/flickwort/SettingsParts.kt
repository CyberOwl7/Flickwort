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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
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
 *   it scrolls along
 */
@Composable
fun SettingsPage(
    title: String,
    onBack: (() -> Unit)?,
    pinned: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.TopCenter) {
        val isWide = maxWidth > maxHeight && maxWidth >= 600.dp
        val isLow = maxHeight < LEAST_FOR_PINNED // what stays in place would leave no room for the rest
        if (pinned != null && isWide) {
            Row {
                Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState())) {
                    PageTitle(title, onBack)
                    Box(Modifier.padding(horizontal = 16.dp)) { pinned() }
                }
                PageContent(Modifier.weight(1f), content)
            }
        } else {
            Column(Modifier.widthIn(max = 640.dp)) {
                PageTitle(title, onBack)
                if (pinned != null && !isLow) Box(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 4.dp)) { pinned() }
                PageContent(Modifier) {
                    if (pinned != null && isLow) pinned()
                    content()
                }
            }
        }
    }
}

@Composable
fun PageTitle(title: String, onBack: (() -> Unit)?) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(start = if (onBack == null) 24.dp else 8.dp, end = 24.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onBack != null) {
            IconButton(onClick = onBack) { Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back)) }
        }
        val style = if (onBack == null) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.titleLarge
        Text(title, Modifier.semantics { heading() }, style = style)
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
fun Group(title: String? = null, content: @Composable ColumnScope.() -> Unit) = Column {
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
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) RowIcon(icon)
        RowText(title, detail, Modifier.weight(1f))
        Icon(painterResource(R.drawable.ic_open), null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
fun RowIcon(@DrawableRes icon: Int) = Box(
    Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.primaryContainer),
    contentAlignment = Alignment.Center,
) {
    Icon(painterResource(icon), null, tint = MaterialTheme.colorScheme.onPrimaryContainer)
}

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
            .toggleable(checked, enabled, Role.Switch, onValueChange = onChange)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) RowIcon(icon)
        RowText(title, detail, Modifier.weight(1f))
        Switch(checked, onCheckedChange = null, enabled = enabled)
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
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                options.forEachIndexed { index, option ->
                    SegmentedButton(
                        selected = option == selected,
                        onClick = { onSelect(option) },
                        shape = SegmentedButtonDefaults.itemShape(index, options.size),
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

@Composable
fun TryIt() {
    var text by rememberSaveable { mutableStateOf("") }
    OutlinedTextField(
        value = text,
        onValueChange = { text = it },
        label = { Text(stringResource(R.string.try_label)) },
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
        minLines = 2,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth(),
    )
}

/** The least height of a screen on which something can stay in place while the rest scrolls. */
private val LEAST_FOR_PINNED = 560.dp

/** What Material leaves on each side of the text of a segment. */
private val SEGMENT_PADDING = 12.dp
private val CARD = RoundedCornerShape(20.dp)

/** How much a card has of the color of the keys. The rest is the background. */
private const val DARK_CARD = 0.6f
