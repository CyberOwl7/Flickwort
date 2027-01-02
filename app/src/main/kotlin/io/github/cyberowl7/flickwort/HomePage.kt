// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import androidx.activity.compose.BackHandler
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
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/** The first screen: what is left to set up, a search, and the way to all settings. */
@Composable
fun HomePage(
    setup: Setup,
    preferences: Preferences,
    look: Look,
    onEnable: () -> Unit,
    onChoose: () -> Unit,
    onOpen: (Screen) -> Unit,
    onFound: (Setting) -> Unit,
) {
    val isDone = setup == Setup.DONE
    var query by rememberSaveable { mutableStateOf("") }
    var isNew by rememberSaveable { mutableStateOf(false) }
    if (!isDone) isNew = true
    BackHandler(isDone && query.isNotEmpty()) { query = "" }
    SettingsPage(stringResource(if (isDone) R.string.app_name else R.string.setup_title), onBack = null, canTry = isDone) {
        if (isDone) {
            SearchField(query) { query = it }
            if (query.isNotBlank()) return@SettingsPage SearchResults(query, preferences, onFound)
        } else {
            SetupSteps(setup, onEnable, onChoose)
        }
        if (isDone && isNew) Welcome(onOpen) { isNew = false }
        Edition.News(preferences)
        Group {
            ScreenRow(Screen.APPEARANCE, stringResource(R.string.two_things, stringResource(look.theme.title), stringResource(look.shape.title)), onOpen)
            ScreenRow(Screen.LANGUAGES, preferences.languages.joinToString { it.ownName }, onOpen)
            ScreenRow(Screen.TYPING, stringResource(if (preferences.corrects) R.string.typing_corrects else R.string.typing_suggests), onOpen)
            ScreenRow(Screen.TOOLS, stringResource(toolSummary(preferences)), onOpen)
            ScreenRow(Screen.TRANSLATION, stringResource(R.string.translation_summary), onOpen)
            ScreenRow(Screen.GESTURES, stringResource(if (preferences.gestures.glides) R.string.gestures_glide else R.string.gestures_no_glide), onOpen)
            ScreenRow(Screen.TOUCH, stringResource(touchSummary(preferences)), onOpen)
        }
        Group {
            ScreenRow(Screen.TIPS, null, onOpen)
            ScreenRow(Screen.ABOUT, null, onOpen)
        }
    }
}

@Composable
private fun ScreenRow(screen: Screen, detail: String?, onOpen: (Screen) -> Unit) =
    LinkRow(stringResource(screen.title), detail, screen.shownIcon) { onOpen(screen) }

/** What to do first, for someone who has just set up Flickwort. */
@Composable
private fun Welcome(onOpen: (Screen) -> Unit, onClose: () -> Unit) {
    Group {
        Row(Modifier.padding(start = 16.dp, end = 4.dp), horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(painterResource(R.drawable.ic_check), null, tint = MaterialTheme.colorScheme.primary)
            Text(stringResource(R.string.setup_done), Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleMedium)
            IconButton(onClose) { Icon(painterResource(R.drawable.ic_remove), stringResource(R.string.say_close)) }
        }
        LinkRow(stringResource(R.string.welcome_languages), stringResource(R.string.welcome_languages_detail), Screen.LANGUAGES.shownIcon) { onOpen(Screen.LANGUAGES) }
        LinkRow(stringResource(R.string.welcome_tips), stringResource(R.string.welcome_tips_detail), Screen.TIPS.shownIcon) { onOpen(Screen.TIPS) }
    }
    TryIt()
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
