// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

/** The first screen: what is left to set up, a place to type, and the way to all settings. */
@Composable
fun HomePage(
    setup: Setup,
    preferences: Preferences,
    look: Look,
    onEnable: () -> Unit,
    onChoose: () -> Unit,
    onOpen: (Screen) -> Unit,
) {
    SettingsPage(stringResource(if (setup == Setup.DONE) R.string.app_name else R.string.setup_title), onBack = null) {
        if (setup == Setup.DONE) SetupDone() else SetupSteps(setup, onEnable, onChoose)
        Edition.News(preferences)
        if (setup == Setup.DONE) TryIt()
        Group {
            LinkRow(
                stringResource(R.string.appearance),
                stringResource(R.string.two_things, stringResource(look.theme.title), stringResource(look.shape.title)),
                R.drawable.ic_look,
            ) { onOpen(Screen.APPEARANCE) }
            LinkRow(
                stringResource(R.string.languages),
                preferences.languages.joinToString { it.ownName },
                R.drawable.ic_language,
            ) { onOpen(Screen.LANGUAGES) }
            LinkRow(
                stringResource(R.string.typing),
                stringResource(if (preferences.corrects) R.string.typing_corrects else R.string.typing_suggests),
                R.drawable.ic_typing,
            ) { onOpen(Screen.TYPING) }
            LinkRow(stringResource(R.string.tools), stringResource(toolSummary(preferences)), R.drawable.ic_clipboard) {
                onOpen(Screen.TOOLS)
            }
            LinkRow(stringResource(R.string.translation), stringResource(R.string.translation_summary), R.drawable.ic_translate) {
                onOpen(Screen.TRANSLATION)
            }
            LinkRow(
                stringResource(R.string.gestures),
                stringResource(if (preferences.gestures.glides) R.string.gestures_glide else R.string.gestures_no_glide),
                R.drawable.ic_gestures,
            ) { onOpen(Screen.GESTURES) }
            LinkRow(stringResource(R.string.touch), stringResource(touchSummary(preferences)), R.drawable.ic_touch) {
                onOpen(Screen.TOUCH)
            }
        }
        Group {
            LinkRow(stringResource(R.string.tips), icon = R.drawable.ic_tips) { onOpen(Screen.TIPS) }
            LinkRow(stringResource(R.string.about), icon = R.drawable.ic_about) { onOpen(Screen.ABOUT) }
        }
    }
}

private fun toolSummary(preferences: Preferences) = when (preferences.toolPlace) {
    ToolPlace.STRIP -> R.string.tools_strip
    ToolPlace.BAR -> R.string.tools_bar
    ToolPlace.OFF -> R.string.tools_off
}

private fun touchSummary(preferences: Preferences) = when {
    preferences.vibrate && preferences.clicks -> R.string.touch_both
    preferences.vibrate -> R.string.touch_vibrates
    preferences.clicks -> R.string.touch_clicks
    else -> R.string.touch_silent
}

@Composable
private fun SetupDone() = Row(
    Modifier.padding(horizontal = 8.dp),
    horizontalArrangement = Arrangement.spacedBy(8.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    Icon(painterResource(R.drawable.ic_check), null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
    Text(stringResource(R.string.setup_done))
}

@Composable
private fun SetupSteps(setup: Setup, onEnable: () -> Unit, onChoose: () -> Unit) = Group {
    Step(1, stringResource(R.string.setup_enable), stringResource(R.string.setup_enable_detail), setup == Setup.ENABLE, setup > Setup.ENABLE, onEnable)
    Step(2, stringResource(R.string.setup_choose), stringResource(R.string.setup_choose_detail), setup == Setup.CHOOSE, setup > Setup.CHOOSE, onChoose)
}

/** One step of the setup. Only the [current][isCurrent] one can be taken. */
@Composable
private fun Step(number: Int, title: String, detail: String, isCurrent: Boolean, isDone: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        val circle = Modifier.size(32.dp * LocalDensity.current.fontScale.coerceIn(1f, 1.5f)).clip(CircleShape)
        Box(
            if (isCurrent || isDone) circle.background(colors.primary) else circle.border(1.dp, colors.outline, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            if (isDone) {
                Icon(painterResource(R.drawable.ic_check), stringResource(R.string.setup_step_done), Modifier.size(18.dp), tint = colors.onPrimary)
            } else {
                Text(number.toString(), color = if (isCurrent) colors.onPrimary else colors.onSurfaceVariant)
            }
        }
        if (isCurrent) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(detail, Modifier.padding(top = 4.dp))
                Button(onClick) { Text(title) }
            }
        } else {
            Text(title, Modifier.padding(top = 4.dp).alpha(if (isDone) 0.7f else 1f))
        }
    }
}
