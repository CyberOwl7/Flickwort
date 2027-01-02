// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.annotation.ArrayRes
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import io.github.cyberowl7.flickwort.typing.Gestures
import io.github.cyberowl7.flickwort.typing.Language
import io.github.cyberowl7.flickwort.typing.TakesBack

// The smaller screens of the settings.

@Composable
fun LanguagesPage(
    preferences: Preferences,
    onBack: () -> Unit,
    onOpen: (Screen) -> Unit,
) = SettingsPage(stringResource(R.string.languages), onBack, canTry = true) {
    var languages by remember { mutableStateOf(preferences.languages) }
    var choice by remember { mutableStateOf(preferences.languageChoice) }
    var ranks by remember { mutableStateOf(preferences.ranksLanguages) }
    var ladder by remember(languages) { mutableStateOf(preferences.ladder) }
    DisposableEffect(Unit) { // a language is turned on when its download is done
        val update = { languages = preferences.languages }
        preferences.listen(update)
        onDispose { preferences.stopListening(update) }
    }
    val languageRows = @Composable { rows: List<Language> ->
        for (language in rows) {
            val isOn = language in languages
            // one has to stay
            Edition.LanguageRow(language, isOn, enabled = !isOn || languages.size > 1) { turnOn ->
                languages = Language.entries.filter { if (it == language) turnOn else it in languages }
                preferences.languages = languages
            }
        }
    }
    val (forFun, real) = Language.entries.partition { it.speech != null }
    Group { languageRows(real) }
    if (languages.size == 1) Note(stringResource(R.string.languages_one))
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
                    name = { stringResource(it.title) },
                ) {
                    choice = it
                    preferences.languageChoice = it
                }
            }
        }
    }
    if (languages.size > 1) Note(stringResource(choice.detail))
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
    Group(stringResource(R.string.languages_for_fun)) {
        languageRows(forFun)
        if (languages.any { it.speech != null }) SettingSwitch(R.string.speech_preview, R.string.speech_preview_detail, preferences::previewsSpeech)
        Text(
            stringResource(R.string.speech_detail),
            Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 12.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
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
fun WordPacksPage(preferences: Preferences, onBack: () -> Unit) = SettingsPage(stringResource(R.string.word_packs), onBack, canTry = true) {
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
    SettingsPage(stringResource(R.string.typing), onBack, canTry = true) {
        val context = LocalContext.current
        val words = learnedWords(memory)
        val shortcuts = shortcutsOf(shortcutMemory)
        val report = reportOf(reportMemory)
        var hasHabits by remember { mutableStateOf(memory.hasHabits) }
        var asksToForget by rememberSaveable { mutableStateOf(false) }
        Group(stringResource(R.string.typing_words)) {
            SettingSwitch(R.string.correct, R.string.correct_detail, preferences::corrects)
            SettingSwitch(R.string.next_words, R.string.next_words_detail, preferences::offersNext)
            SettingSwitch(R.string.rude_words, R.string.rude_words_detail, preferences::allowsRudeWords)
        }
        TakesBackGroup(preferences)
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
            SettingSwitch(R.string.mend, R.string.mend_detail, preferences::mendsSentences)
            SettingSwitch(R.string.capitalize, R.string.capitalize_detail, preferences::capitalizes)
            SettingSwitch(R.string.choose_marks, R.string.choose_marks_detail, preferences::choosesMarks)
            SettingSwitch(R.string.add_commas, R.string.add_commas_detail, preferences::addsCommas)
            SettingSwitch(R.string.double_space, R.string.double_space_detail, preferences::doubleSpacePeriod)
        }
        Group(stringResource(R.string.typing_spelling)) {
            SettingSwitch(R.string.show_check, R.string.show_check_detail, preferences::showsCheck)
            LinkRow(
                stringResource(R.string.spell_checker),
                stringResource(if (checksSpelling == true) R.string.spell_checker_on else R.string.spell_checker_detail),
            ) { SpellChecker.openSettings(context) }
            SettingSwitch(R.string.checks_everywhere, R.string.checks_everywhere_detail, preferences::checksEverywhere)
        }

        if (asksToForget) {
            ForgetDialog(stringResource(R.string.forget_habits_question), onDismiss = { asksToForget = false }) {
                memory.forgetHabits()
                hasHabits = false
            }
        }
    }

/** Lets the user choose when backspace brings back a word that Flickwort has changed. */
@Composable
private fun TakesBackGroup(preferences: Preferences) {
    var chosen by remember { mutableStateOf(preferences.takesBack) }
    val (titles, details) = TakesBack.entries.map {
        when (it) {
            TakesBack.SECOND_PRESS -> R.string.takes_back_second to R.string.takes_back_second_detail
            TakesBack.FIRST_PRESS -> R.string.takes_back_first to R.string.takes_back_first_detail
            TakesBack.NEVER -> R.string.takes_back_never to R.string.takes_back_never_detail
        }
    }.unzip()
    Group(stringResource(R.string.takes_back)) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            Segments(TakesBack.entries, chosen, name = { stringResource(titles[it.ordinal]) }) {
                chosen = it
                preferences.takesBack = it
            }
            Text(
                stringResource(details[chosen.ordinal]),
                Modifier.padding(top = 8.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

/** Where the tools for selecting, copying and pasting are, which ones, and what happens to copied texts. */
@Composable
fun ToolsPage(preferences: Preferences, onBack: () -> Unit) = SettingsPage(stringResource(R.string.tools), onBack, canTry = true) {
    var place by remember { mutableStateOf(preferences.toolPlace) }
    var tools by remember { mutableStateOf(preferences.tools) }
    Group(stringResource(R.string.tool_place)) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            Segments(
                ToolPlace.entries,
                place,
                name = { stringResource(it.title) },
            ) {
                place = it
                preferences.toolPlace = it
            }
            Text(
                stringResource(place.detail),
                Modifier.padding(top = 8.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
    Group(stringResource(R.string.clipboard)) {
        SettingSwitch(R.string.offer_clips, R.string.offer_clips_detail, preferences::offersClips)
        SettingSwitch(R.string.remember_clips, R.string.remember_clips_detail, preferences::remembersClips)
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
fun GesturesPage(preferences: Preferences, onBack: () -> Unit) = SettingsPage(stringResource(R.string.gestures), onBack, canTry = true) {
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
}

@Composable
fun TouchPage(preferences: Preferences, onBack: () -> Unit) = SettingsPage(stringResource(R.string.touch), onBack, canTry = true) {
    var holdTime by remember { mutableStateOf(preferences.holdTime) }
    Group {
        SettingSwitch(R.string.vibrate, R.string.vibrate_detail, preferences::vibrate)
        SettingSwitch(R.string.clicks, R.string.clicks_detail, preferences::clicks)
    }
    Group(stringResource(R.string.hold_time)) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            Segments(
                HoldTime.entries,
                holdTime,
                name = { stringResource(it.title) },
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
}

@Composable
fun TipsPage(onBack: () -> Unit) = SettingsPage(stringResource(R.string.tips), onBack, canTry = true) {
    for (tips in Tips.entries) {
        Group(stringResource(tips.title)) {
            // each gesture is followed by what it does
            for ((index, tip) in stringArrayResource(tips.texts).toList().chunked(2).withIndex()) {
                val (gesture, effect) = tip
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp).semantics(mergeDescendants = true) {},
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TipPicture(tips.pictures[index])
                    RowText(gesture, effect, Modifier.weight(1f))
                }
            }
        }
    }
}

/** The tips, and a [picture][pictures] of the key or button that each is about: an icon, or what is written on the key. */
enum class Tips(@param:StringRes val title: Int, @param:ArrayRes val texts: Int, val pictures: List<Any>) {
    WRITE(
        R.string.tips_write,
        R.array.tips_write,
        listOf(R.drawable.ic_gestures, R.drawable.ic_to_down, "é", "?123", R.drawable.ic_shift, R.drawable.ic_space),
    ),
    FIX(
        R.string.tips_fix,
        R.array.tips_fix,
        listOf(
            R.drawable.ic_check_text, R.drawable.ic_check_text, R.drawable.ic_backspace, R.drawable.ic_undo, R.drawable.ic_backspace,
            R.drawable.ic_typing, R.drawable.ic_space, R.drawable.ic_remove,
        ),
    ),
    MORE(
        R.string.tips_more,
        R.array.tips_more,
        listOf(
            R.drawable.ic_split, R.drawable.ic_tools, R.drawable.ic_edit_text, R.drawable.ic_clipboard, R.drawable.ic_emoji, R.drawable.ic_search,
            R.drawable.ic_key, "👍", R.drawable.ic_enter, ",", R.drawable.ic_space,
        ),
    ),
}

@Composable
private fun TipPicture(picture: Any) = when (picture) {
    is Int -> RowIcon(picture)
    // it is only a picture, so it has one size and is not read aloud
    else -> RowPicture {
        val size = with(LocalDensity.current) { (if (picture.toString().length > 1 && picture != "👍") 12.dp else 20.dp).toSp() }
        Text(picture.toString(), Modifier.clearAndSetSemantics {}, color = MaterialTheme.colorScheme.onPrimaryContainer, fontSize = size)
    }
}

@Composable
fun AboutPage(
    preferences: Preferences,
    onBack: () -> Unit,
    onOpen: (Screen) -> Unit,
) = SettingsPage(stringResource(R.string.about), onBack) {
    val context = LocalContext.current
    Note(stringResource(R.string.about_version, BuildConfig.VERSION_NAME))
    Note(stringResource(R.string.about_privacy))
    Edition.UpdateSettings(preferences)
    Group {
        SettingSwitch(R.string.allow_backup, R.string.allow_backup_detail, preferences::allowsBackup)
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
