// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.tapling

import android.content.Intent
import android.database.ContentObserver
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import io.github.cyberowl7.tapling.typing.Language

/** Setting up Tapling, and its few settings. */
class MainActivity : ComponentActivity() {
    private enum class Setup { ENABLE, CHOOSE, DONE }

    private var setup by mutableStateOf(Setup.ENABLE)
    private val inputMethods by lazy { getSystemService(InputMethodManager::class.java) }

    /** The keyboard picker can close a moment before the choice is stored. */
    private val choiceObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
            setup = findSetup()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setup = findSetup()
        val preferences = Preferences(this)
        setContent {
            var theme by remember { mutableStateOf(preferences.theme) }
            TaplingTheme(theme.isDark(LocalConfiguration.current)) {
                Surface(Modifier.fillMaxSize()) {
                    Column(
                        Modifier
                            .safeDrawingPadding()
                            .imePadding()
                            .verticalScroll(rememberScrollState())
                            .padding(24.dp)
                            .widthIn(max = 560.dp),
                        verticalArrangement = Arrangement.spacedBy(24.dp),
                    ) {
                        SetupCard()
                        TryIt()
                        LanguageSwitches(preferences)
                        ThemeChoice(theme) {
                            theme = it
                            preferences.theme = it
                        }
                        CorrectionSettings(preferences, WordMemory.of(this@MainActivity))
                        VibrateSwitch(preferences)
                        Tips()
                        About()
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        val choice = Settings.Secure.getUriFor(Settings.Secure.DEFAULT_INPUT_METHOD)
        contentResolver.registerContentObserver(choice, false, choiceObserver)
        setup = findSetup()
    }

    override fun onStop() {
        contentResolver.unregisterContentObserver(choiceObserver)
        super.onStop()
    }

    /** Also called when the keyboard picker or Android's settings are closed. */
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) setup = findSetup()
    }

    private fun findSetup(): Setup {
        val current = Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
        return when {
            inputMethods.enabledInputMethodList.none { it.packageName == packageName } -> Setup.ENABLE
            current?.substringBefore('/') != packageName -> Setup.CHOOSE
            else -> Setup.DONE
        }
    }

    @Composable
    private fun SetupCard() {
        val titleStyle = MaterialTheme.typography.headlineMedium
        if (setup == Setup.DONE) {
            Text(stringResource(R.string.setup_done), style = titleStyle)
            return
        }
        Text(stringResource(R.string.setup_title), style = titleStyle)
        Card {
            Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                if (setup == Setup.ENABLE) {
                    Text(stringResource(R.string.setup_enable_detail))
                    Button(onClick = { startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)) }) {
                        Text(stringResource(R.string.setup_enable))
                    }
                } else {
                    Text(stringResource(R.string.setup_choose_detail))
                    Button(onClick = { inputMethods.showInputMethodPicker() }) {
                        Text(stringResource(R.string.setup_choose))
                    }
                }
            }
        }
    }
}

@Composable
private fun TaplingTheme(isDark: Boolean, content: @Composable () -> Unit) {
    val palette = if (isDark) Palette.DARK else Palette.LIGHT
    val colors = if (isDark) darkColorScheme() else lightColorScheme()
    MaterialTheme(
        colors.copy(
            primary = Color(palette.accent),
            onPrimary = Color(palette.onAccent),
            secondaryContainer = Color(palette.functionKey),
            onSecondaryContainer = Color(palette.text),
            background = Color(palette.background),
            surface = Color(palette.background),
            onSurface = Color(palette.text),
            onSurfaceVariant = Color(palette.faint),
            surfaceContainerHighest = Color(palette.key),
        ),
        content = content,
    )
}

@Composable
private fun TryIt() {
    var text by rememberSaveable { mutableStateOf("") }
    OutlinedTextField(
        value = text,
        onValueChange = { text = it },
        label = { Text(stringResource(R.string.try_label)) },
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
        minLines = 2,
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun ThemeChoice(selected: Theme, onSelect: (Theme) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.theme), style = MaterialTheme.typography.titleMedium)
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            Theme.entries.forEachIndexed { index, theme ->
                SegmentedButton(
                    selected = theme == selected,
                    onClick = { onSelect(theme) },
                    shape = SegmentedButtonDefaults.itemShape(index, Theme.entries.size),
                ) {
                    Text(
                        stringResource(
                            when (theme) {
                                Theme.SYSTEM -> R.string.theme_system
                                Theme.LIGHT -> R.string.theme_light
                                Theme.DARK -> R.string.theme_dark
                            },
                        ),
                    )
                }
            }
        }
    }
}

@Composable
private fun LanguageSwitches(preferences: Preferences) {
    var languages by remember { mutableStateOf(preferences.languages) }
    Column {
        Text(stringResource(R.string.languages), style = MaterialTheme.typography.titleMedium)
        for (language in Language.entries) {
            val isOn = language in languages
            // one has to stay
            SwitchRow(language.ownName, isOn, enabled = !isOn || languages.size > 1) { turnOn ->
                languages = Language.entries.filter { if (it == language) turnOn else it in languages }
                preferences.languages = languages
            }
        }
        Text(stringResource(R.string.languages_detail), style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun VibrateSwitch(preferences: Preferences) {
    var vibrate by remember { mutableStateOf(preferences.vibrate) }
    SwitchRow(stringResource(R.string.vibrate), vibrate, style = MaterialTheme.typography.titleMedium) {
        vibrate = it
        preferences.vibrate = it
    }
}

@Composable
fun SwitchRow(
    text: String,
    checked: Boolean,
    enabled: Boolean = true,
    style: TextStyle = MaterialTheme.typography.bodyLarge,
    onChange: (Boolean) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().toggleable(checked, enabled, Role.Switch, onValueChange = onChange),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, style = style)
        Switch(checked, onCheckedChange = null, modifier = Modifier.padding(vertical = 8.dp), enabled = enabled)
    }
}

@Composable
private fun Tips() {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.tips), style = MaterialTheme.typography.titleMedium)
        for (tip in listOf(R.string.tip_numbers, R.string.tip_comma, R.string.tip_space, R.string.tip_shift, R.string.tip_undo)) {
            Text(stringResource(tip))
        }
    }
}

@Composable
private fun About() {
    val context = LocalContext.current
    var showsLicenses by rememberSaveable { mutableStateOf(false) }
    Column {
        Text(stringResource(R.string.about), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.about_version, BuildConfig.VERSION_NAME), Modifier.padding(top = 8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = {
                val source = "https://github.com/CyberOwl7/Tapling".toUri()
                // there may be no browser
                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, source)) }
            }) { Text(stringResource(R.string.source_code)) }
            TextButton(onClick = { showsLicenses = true }) { Text(stringResource(R.string.word_list_licenses)) }
        }
    }
    if (showsLicenses) {
        val licenses = remember {
            listOf("scowl", "frequencies", "context", "german").map { name ->
                context.assets.open("licenses/$name.txt").use { it.reader().readText() }
            }
        }
        AlertDialog(
            onDismissRequest = { showsLicenses = false },
            confirmButton = {
                TextButton(onClick = { showsLicenses = false }) { Text(stringResource(R.string.close)) }
            },
            title = { Text(stringResource(R.string.word_list_licenses)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    for (license in licenses) Text(license, Modifier.padding(bottom = 24.dp), style = MaterialTheme.typography.bodySmall)
                }
            },
        )
    }
}
