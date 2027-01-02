// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource

/** The settings for translating the text field. */
@Composable
fun TranslationPage(preferences: Preferences, onBack: () -> Unit) = SettingsPage(stringResource(R.string.translation), onBack, canTry = true) {
    val context = LocalContext.current
    var targets by remember { mutableStateOf(preferences.translationTargets) }
    var changes by remember { mutableIntStateOf(0) }
    DisposableEffect(Unit) { // there are more languages with another translator or after a download
        val update: () -> Unit = { changes++ }
        preferences.listen(update)
        onDispose { preferences.stopListening(update) }
    }
    val languages = remember(changes) {
        val phone = PhoneTranslator(context) { null }.languages
        (phone + Edition.translationService(context, preferences)?.languages.orEmpty()).distinct().sortedBy { languageName(context, it) }
    }
    Note(stringResource(R.string.translation_detail))
    Edition.TranslatorSettings(preferences)
    Edition.translationService(context, preferences)?.let { service ->
        Group(stringResource(R.string.preview)) {
            var isOn by remember(changes) { mutableStateOf(preferences.previewsOnline) }
            SwitchRow(stringResource(R.string.preview_online, service.title), isOn, stringResource(R.string.preview_online_detail, service.title)) {
                isOn = it
                preferences.previewsOnline = it
            }
        }
    }
    if (languages.isNotEmpty()) {
        Group(stringResource(R.string.translation_targets)) {
            for (code in languages) {
                val isOn = code in targets
                // with only one, there would be nothing to translate it into
                val enabled = !isOn || languages.count { it in targets } > 2
                SwitchRow(languageName(context, code), isOn, enabled = enabled) { turnOn ->
                    targets = if (turnOn) targets + code else targets - code
                    preferences.translationTargets = targets
                }
            }
        }
    }
    Note(stringResource(R.string.translation_privacy))
}
