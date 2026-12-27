// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import android.content.Intent
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import io.github.cyberowl7.flickwort.typing.Gestures
import io.github.cyberowl7.flickwort.typing.Language

// The smaller screens of the settings.

@Composable
fun LanguagesPage(preferences: Preferences, onBack: () -> Unit) = SettingsPage(stringResource(R.string.languages), onBack) {
    var languages by remember { mutableStateOf(preferences.languages) }
    Group {
        for (language in Language.entries) {
            val isOn = language in languages
            // one has to stay
            SwitchRow(language.ownName, isOn, enabled = !isOn || languages.size > 1) { turnOn ->
                languages = Language.entries.filter { if (it == language) turnOn else it in languages }
                preferences.languages = languages
            }
        }
    }
    Note(stringResource(R.string.languages_detail))
}

/** @param checksSpelling whether Flickwort is the phone's spell checker, or null if that is unknown */
@Composable
fun TypingPage(
    preferences: Preferences,
    memory: WordMemory,
    shortcutMemory: ShortcutMemory,
    checksSpelling: Boolean?,
    onBack: () -> Unit,
    onOpen: (Screen) -> Unit,
) =
    SettingsPage(stringResource(R.string.typing), onBack) {
        val context = LocalContext.current
        var corrects by remember { mutableStateOf(preferences.corrects) }
        var allowsRudeWords by remember { mutableStateOf(preferences.allowsRudeWords) }
        var capitalizes by remember { mutableStateOf(preferences.capitalizes) }
        var makesPeriods by remember { mutableStateOf(preferences.doubleSpacePeriod) }
        var choosesMarks by remember { mutableStateOf(preferences.choosesMarks) }
        var addsCommas by remember { mutableStateOf(preferences.addsCommas) }
        var remembersClips by remember { mutableStateOf(preferences.remembersClips) }
        var checksEverywhere by remember { mutableStateOf(preferences.checksEverywhere) }
        var offersNext by remember { mutableStateOf(preferences.offersNext) }
        val words = learnedWords(memory)
        val shortcuts = shortcutsOf(shortcutMemory)
        var hasHabits by remember { mutableStateOf(memory.hasHabits) }
        var asksToForget by rememberSaveable { mutableStateOf(false) }
        Group {
            SwitchRow(stringResource(R.string.correct), corrects, stringResource(R.string.correct_detail)) {
                corrects = it
                preferences.corrects = it
            }
            SwitchRow(stringResource(R.string.rude_words), allowsRudeWords, stringResource(R.string.rude_words_detail)) {
                allowsRudeWords = it
                preferences.allowsRudeWords = it
            }
            LinkRow(
                stringResource(R.string.learned_words),
                if (words.isEmpty()) stringResource(R.string.learned_words_zero)
                else pluralStringResource(R.plurals.learned_words_count, words.size, words.size),
            ) { onOpen(Screen.LEARNED_WORDS) }
            LinkRow(
                stringResource(R.string.shortcuts),
                if (shortcuts.isEmpty()) stringResource(R.string.shortcuts_none)
                else pluralStringResource(R.plurals.shortcuts_count, shortcuts.size, shortcuts.size),
            ) { onOpen(Screen.SHORTCUTS) }
        }
        Group {
            SwitchRow(stringResource(R.string.next_words), offersNext, stringResource(R.string.next_words_detail)) {
                offersNext = it
                preferences.offersNext = it
            }
            if (hasHabits) {
                LinkRow(stringResource(R.string.forget_habits), stringResource(R.string.forget_habits_detail)) { asksToForget = true }
            }
        }
        Group {
            LinkRow(
                stringResource(R.string.spell_checker),
                stringResource(if (checksSpelling == true) R.string.spell_checker_on else R.string.spell_checker_detail),
            ) { SpellChecker.openSettings(context) }
            SwitchRow(stringResource(R.string.checks_everywhere), checksEverywhere, stringResource(R.string.checks_everywhere_detail)) {
                checksEverywhere = it
                preferences.checksEverywhere = it
            }
        }
        Group {
            SwitchRow(stringResource(R.string.capitalize), capitalizes, stringResource(R.string.capitalize_detail)) {
                capitalizes = it
                preferences.capitalizes = it
            }
            SwitchRow(stringResource(R.string.choose_marks), choosesMarks, stringResource(R.string.choose_marks_detail)) {
                choosesMarks = it
                preferences.choosesMarks = it
            }
            SwitchRow(stringResource(R.string.add_commas), addsCommas, stringResource(R.string.add_commas_detail)) {
                addsCommas = it
                preferences.addsCommas = it
            }
            SwitchRow(stringResource(R.string.double_space), makesPeriods, stringResource(R.string.double_space_detail)) {
                makesPeriods = it
                preferences.doubleSpacePeriod = it
            }
        }
        Group {
            SwitchRow(stringResource(R.string.remember_clips), remembersClips, stringResource(R.string.remember_clips_detail)) {
                remembersClips = it
                preferences.remembersClips = it
            }
        }
        TryIt()

        if (asksToForget) {
            ForgetDialog(stringResource(R.string.forget_habits_question), onDismiss = { asksToForget = false }) {
                memory.forgetHabits()
                hasHabits = false
            }
        }
    }

@Composable
fun GesturesPage(preferences: Preferences, onBack: () -> Unit) = SettingsPage(stringResource(R.string.gestures), onBack) {
    var gestures by remember { mutableStateOf(preferences.gestures) }
    val change = { changed: Gestures ->
        gestures = changed
        preferences.gestures = changed
    }
    Group {
        SwitchRow(stringResource(R.string.glide), gestures.glides, stringResource(R.string.glide_detail)) {
            change(gestures.copy(glides = it))
        }
        SwitchRow(stringResource(R.string.flick), gestures.flicks, stringResource(R.string.flick_detail)) {
            change(gestures.copy(flicks = it))
        }
    }
    Group {
        SwitchRow(stringResource(R.string.slide_space), gestures.movesCursor, stringResource(R.string.slide_space_detail)) {
            change(gestures.copy(movesCursor = it))
        }
        SwitchRow(stringResource(R.string.slide_backspace), gestures.deletesWords, stringResource(R.string.slide_backspace_detail)) {
            change(gestures.copy(deletesWords = it))
        }
        SwitchRow(stringResource(R.string.slide_symbols), gestures.opensNumberPad, stringResource(R.string.slide_symbols_detail)) {
            change(gestures.copy(opensNumberPad = it))
        }
    }
    TryIt()
}

@Composable
fun TouchPage(preferences: Preferences, onBack: () -> Unit) = SettingsPage(stringResource(R.string.touch), onBack) {
    var vibrates by remember { mutableStateOf(preferences.vibrate) }
    var clicks by remember { mutableStateOf(preferences.clicks) }
    var holdTime by remember { mutableStateOf(preferences.holdTime) }
    Group {
        SwitchRow(stringResource(R.string.vibrate), vibrates, stringResource(R.string.vibrate_detail)) {
            vibrates = it
            preferences.vibrate = it
        }
        SwitchRow(stringResource(R.string.clicks), clicks, stringResource(R.string.clicks_detail)) {
            clicks = it
            preferences.clicks = it
        }
    }
    Group(stringResource(R.string.hold_time)) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            Segments(
                HoldTime.entries,
                holdTime,
                name = {
                    stringResource(
                        when (it) {
                            HoldTime.SHORT -> R.string.hold_time_short
                            HoldTime.NORMAL -> R.string.hold_time_normal
                            HoldTime.LONG -> R.string.hold_time_long
                        },
                    )
                },
                onSelect = {
                    holdTime = it
                    preferences.holdTime = it
                },
            )
            Text(
                stringResource(R.string.hold_time_detail),
                Modifier.padding(top = 8.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
    TryIt()
}

@Composable
fun TipsPage(onBack: () -> Unit) = SettingsPage(stringResource(R.string.tips), onBack) {
    Group {
        val tips = listOf(
            R.string.tip_glide, R.string.tip_flick, R.string.tip_accents, R.string.tip_number_pad, R.string.tip_slide_space, R.string.tip_select, R.string.tip_slide_backspace,
            R.string.tip_undo_button, R.string.tip_undo, R.string.tip_revisit, R.string.tip_hide, R.string.tip_shortcuts, R.string.tip_emoji, R.string.tip_emoji_search,
            R.string.tip_shift, R.string.tip_comma, R.string.tip_space,
        )
        for (tip in tips) {
            Text(stringResource(tip), Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
        }
    }
}

@Composable
fun AboutPage(
    preferences: Preferences,
    onBack: () -> Unit,
    onOpen: (Screen) -> Unit,
) = SettingsPage(stringResource(R.string.about), onBack) {
    val context = LocalContext.current
    var allowsBackup by remember { mutableStateOf(preferences.allowsBackup) }
    Note(stringResource(R.string.about_version, BuildConfig.VERSION_NAME))
    Note(stringResource(R.string.about_privacy))
    Group {
        SwitchRow(stringResource(R.string.allow_backup), allowsBackup, stringResource(R.string.allow_backup_detail)) {
            allowsBackup = it
            preferences.allowsBackup = it
        }
    }
    Group {
        LinkRow(stringResource(R.string.source_code), SOURCE.removePrefix("https://")) {
            // there may be no browser
            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, SOURCE.toUri())) }
        }
        LinkRow(stringResource(R.string.license)) { onOpen(Screen.GPL) }
        LinkRow(stringResource(R.string.library_licenses)) { onOpen(Screen.LIBRARY_LICENSES) }
        LinkRow(stringResource(R.string.word_list_licenses)) { onOpen(Screen.WORD_LICENSES) }
    }
}

/** @param names the files in assets/licenses to show, without their ending */
@Composable
fun LicensesPage(@StringRes title: Int, names: List<String>, onBack: () -> Unit) = SettingsPage(stringResource(title), onBack) {
    val context = LocalContext.current
    val licenses = remember(names) {
        names.map { name ->
            context.assets.open("licenses/$name.txt").use { it.reader().readText() }
        }
    }
    for (license in licenses) {
        Group { Text(license, Modifier.padding(horizontal = 16.dp, vertical = 12.dp), style = MaterialTheme.typography.bodySmall) }
    }
}

private const val SOURCE = "https://github.com/CyberOwl7/Flickwort"
