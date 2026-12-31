// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import io.github.cyberowl7.flickwort.typing.Gestures
import io.github.cyberowl7.flickwort.typing.Language

// The smaller screens of the settings.

@Composable
fun LanguagesPage(
    preferences: Preferences,
    onBack: () -> Unit,
    onOpen: (Screen) -> Unit,
) = SettingsPage(stringResource(R.string.languages), onBack) {
    var languages by remember { mutableStateOf(preferences.languages) }
    var choice by remember { mutableStateOf(preferences.languageChoice) }
    var ranks by remember { mutableStateOf(preferences.ranksLanguages) }
    var ladder by remember(languages) { mutableStateOf(preferences.ladder) }
    DisposableEffect(Unit) { // a language is turned on when its download is done
        val update = { languages = preferences.languages }
        preferences.listen(update)
        onDispose { preferences.stopListening(update) }
    }
    Group {
        for (language in Language.entries) {
            val isOn = language in languages
            // one has to stay
            Edition.LanguageRow(language, isOn, enabled = !isOn || languages.size > 1) { turnOn ->
                languages = Language.entries.filter { if (it == language) turnOn else it in languages }
                preferences.languages = languages
            }
        }
    }
    if (languages.any { it.speech != null }) Note(stringResource(R.string.speech_detail))
    Group {
        val packs = WordPack.entries.filter { pack -> languages.any { pack in preferences.packs(it.base) } }
        LinkRow(
            stringResource(R.string.word_packs),
            if (packs.isEmpty()) stringResource(R.string.word_packs_none) else packs.map { stringResource(it.title) }.joinToString(),
        ) { onOpen(Screen.WORD_PACKS) }
    }
    if (languages.size > 1) {
        Group(stringResource(R.string.language_choice)) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                Segments(
                    LanguageChoice.entries,
                    choice,
                    name = {
                        stringResource(
                            when (it) {
                                LanguageChoice.FOUND -> R.string.language_found
                                LanguageChoice.MIXED -> R.string.language_mixed
                                LanguageChoice.PICKED -> R.string.language_picked
                            },
                        )
                    },
                ) {
                    choice = it
                    preferences.languageChoice = it
                }
            }
        }
    }
    val detail = when {
        languages.size == 1 -> R.string.languages_one
        choice == LanguageChoice.FOUND -> R.string.language_found_detail
        choice == LanguageChoice.MIXED -> R.string.language_mixed_detail
        else -> R.string.language_picked_detail
    }
    Note(stringResource(detail))
    // whoever picks the language needs no guess
    if (languages.size > 1 && choice != LanguageChoice.PICKED) {
        Group(stringResource(R.string.language_ladder)) {
            val ladderDetail = if (choice == LanguageChoice.FOUND) R.string.rank_languages_found else R.string.rank_languages_mixed
            SwitchRow(stringResource(R.string.rank_languages), ranks, stringResource(ladderDetail)) {
                ranks = it
                preferences.ladder = ladder // so that it stays when the user types in another language
                preferences.ranksLanguages = it
            }
            if (ranks) {
                ladder.forEachIndexed { index, language ->
                    LadderRow(index + 1, language.ownName, canRise = index > 0) {
                        ladder = ladder.toMutableList().apply { add(index - 1, removeAt(index)) }
                        preferences.ladder = ladder
                    }
                }
            }
        }
    }
    KeysGroup(preferences, languages)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        val context = LocalContext.current
        Group {
            LinkRow(stringResource(R.string.app_language), stringResource(R.string.app_language_name)) {
                val page = Intent(Settings.ACTION_APP_LOCALE_SETTINGS, "package:${context.packageName}".toUri())
                // some phones may not have this page
                runCatching { context.startActivity(page) }
                    .recoverCatching { context.startActivity(Intent(Settings.ACTION_SETTINGS)) }
            }
        }
    }
}

/** Lets the user keep one layout for all [languages] that fit on it. */
@Composable
private fun KeysGroup(preferences: Preferences, languages: List<Language>) {
    // nothing changes for someone who only types in one language and likes its keys, but they may be used to others
    val options = Language.withOwnKeys.filter { keys -> languages.any { it.fitsOn(keys) } }
    if (options.size < 2) return
    var keeps by remember { mutableStateOf(preferences.keepsKeys) }
    var kept by remember { mutableStateOf(preferences.keptKeys) }
    Group(stringResource(R.string.keys)) {
        SwitchRow(stringResource(R.string.keep_keys), keeps, stringResource(R.string.keep_keys_detail)) {
            keeps = it
            preferences.keepsKeys = it
        }
        if (keeps) {
            Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp)) {
                Segments(options, kept, name = { it.keysName }) {
                    kept = it
                    preferences.keptKeys = it
                }
            }
        }
    }
    if (keeps) Note(stringResource(R.string.keep_keys_marks))
}

/** Lets the user turn on words that only some people write, for each of their languages. */
@Composable
fun WordPacksPage(preferences: Preferences, onBack: () -> Unit) = SettingsPage(stringResource(R.string.word_packs), onBack) {
    val languages = remember { preferences.languages.map { it.base }.distinct() }
    Note(stringResource(if (languages.size > 1) R.string.word_packs_detail_each else R.string.word_packs_detail))
    for (language in languages) {
        var packs by remember { mutableStateOf(preferences.packs(language)) }
        Group(language.ownName) {
            for (pack in WordPack.entries) {
                SwitchRow(stringResource(pack.title), pack in packs, pack.examples(language)) {
                    packs = if (it) packs + pack else packs - pack
                    preferences.setPacks(language, packs)
                }
            }
        }
    }
    TryIt()
}

/** One of several things in an order that the user can change. */
@Composable
private fun LadderRow(place: Int, name: String, canRise: Boolean, onRise: () -> Unit) =
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        RowText("$place. $name", null, Modifier.weight(1f))
        if (canRise) IconButton(onClick = onRise) { Icon(painterResource(R.drawable.ic_up), stringResource(R.string.language_up, name)) }
    }

/** @param checksSpelling whether Flickwort is the phone's spell checker, or null if that is unknown */
@Composable
fun TypingPage(
    preferences: Preferences,
    memory: WordMemory,
    shortcutMemory: ShortcutMemory,
    reportMemory: ReportMemory,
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
        var mendsSentences by remember { mutableStateOf(preferences.mendsSentences) }
        var showsCheck by remember { mutableStateOf(preferences.showsCheck) }
        var addsCommas by remember { mutableStateOf(preferences.addsCommas) }
        var checksEverywhere by remember { mutableStateOf(preferences.checksEverywhere) }
        var offersNext by remember { mutableStateOf(preferences.offersNext) }
        val words = learnedWords(memory)
        val shortcuts = shortcutsOf(shortcutMemory)
        val report = reportOf(reportMemory)
        var hasHabits by remember { mutableStateOf(memory.hasHabits) }
        var asksToForget by rememberSaveable { mutableStateOf(false) }
        Group(stringResource(R.string.typing_words)) {
            SwitchRow(stringResource(R.string.correct), corrects, stringResource(R.string.correct_detail)) {
                corrects = it
                preferences.corrects = it
            }
            SwitchRow(stringResource(R.string.next_words), offersNext, stringResource(R.string.next_words_detail)) {
                offersNext = it
                preferences.offersNext = it
            }
            SwitchRow(stringResource(R.string.rude_words), allowsRudeWords, stringResource(R.string.rude_words_detail)) {
                allowsRudeWords = it
                preferences.allowsRudeWords = it
            }
        }
        Group(stringResource(R.string.typing_yours)) {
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
            LinkRow(
                stringResource(R.string.report),
                if (preferences.keepsReport && report != null) pluralStringResource(R.plurals.report_on, report.words, report.words)
                else stringResource(R.string.report_off),
            ) { onOpen(Screen.REPORT) }
            if (hasHabits) {
                LinkRow(stringResource(R.string.forget_habits), stringResource(R.string.forget_habits_detail)) { asksToForget = true }
            }
        }
        Group(stringResource(R.string.typing_sentences)) {
            SwitchRow(stringResource(R.string.mend), mendsSentences, stringResource(R.string.mend_detail)) {
                mendsSentences = it
                preferences.mendsSentences = it
            }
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
        Group(stringResource(R.string.typing_spelling)) {
            SwitchRow(stringResource(R.string.show_check), showsCheck, stringResource(R.string.show_check_detail)) {
                showsCheck = it
                preferences.showsCheck = it
            }
            LinkRow(
                stringResource(R.string.spell_checker),
                stringResource(if (checksSpelling == true) R.string.spell_checker_on else R.string.spell_checker_detail),
            ) { SpellChecker.openSettings(context) }
            SwitchRow(stringResource(R.string.checks_everywhere), checksEverywhere, stringResource(R.string.checks_everywhere_detail)) {
                checksEverywhere = it
                preferences.checksEverywhere = it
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

/** Where the tools for selecting, copying and pasting are, which ones, and what happens to copied texts. */
@Composable
fun ToolsPage(preferences: Preferences, onBack: () -> Unit) = SettingsPage(stringResource(R.string.tools), onBack) {
    var place by remember { mutableStateOf(preferences.toolPlace) }
    var tools by remember { mutableStateOf(preferences.tools) }
    var offersClips by remember { mutableStateOf(preferences.offersClips) }
    var remembersClips by remember { mutableStateOf(preferences.remembersClips) }
    Group(stringResource(R.string.tool_place)) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            Segments(
                ToolPlace.entries,
                place,
                name = {
                    stringResource(
                        when (it) {
                            ToolPlace.STRIP -> R.string.tool_place_strip
                            ToolPlace.BAR -> R.string.tool_place_bar
                            ToolPlace.OFF -> R.string.tool_place_off
                        },
                    )
                },
            ) {
                place = it
                preferences.toolPlace = it
            }
            Text(
                stringResource(
                    when (place) {
                        ToolPlace.STRIP -> R.string.tool_place_strip_detail
                        ToolPlace.BAR -> R.string.tool_place_bar_detail
                        ToolPlace.OFF -> R.string.tool_place_off_detail
                    },
                ),
                Modifier.padding(top = 8.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
    TryIt()
    Group(stringResource(R.string.clipboard)) {
        SwitchRow(stringResource(R.string.offer_clips), offersClips, stringResource(R.string.offer_clips_detail)) {
            offersClips = it
            preferences.offersClips = it
        }
        SwitchRow(stringResource(R.string.remember_clips), remembersClips, stringResource(R.string.remember_clips_detail)) {
            remembersClips = it
            preferences.remembersClips = it
        }
    }
    if (place != ToolPlace.OFF) {
        Group(stringResource(R.string.tools_shown)) {
            for (tool in Tool.entries) {
                SwitchRow(stringResource(tool.title), tool in tools, stringResource(tool.detail), icon = tool.icon) { shows ->
                    tools = Tool.entries.filter { if (it == tool) shows else it in tools }
                    preferences.tools = tools
                }
            }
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
        SwitchRow(stringResource(R.string.glide_on), gestures.glidesOn, stringResource(R.string.glide_on_detail), enabled = gestures.glides) {
            change(gestures.copy(glidesOn = it))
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
    val tips = listOf(
        R.string.tips_write to R.array.tips_write,
        R.string.tips_fix to R.array.tips_fix,
        R.string.tips_more to R.array.tips_more,
    )
    for ((title, items) in tips) {
        Group(stringResource(title)) {
            // each gesture is followed by what it does
            for ((gesture, effect) in stringArrayResource(items).toList().chunked(2)) {
                RowText(gesture, effect, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp).semantics(mergeDescendants = true) {})
            }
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
    Edition.UpdateSettings(preferences)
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
