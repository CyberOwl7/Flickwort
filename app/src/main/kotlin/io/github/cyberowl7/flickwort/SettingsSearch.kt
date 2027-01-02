// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import androidx.annotation.StringRes
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.cyberowl7.flickwort.typing.Language
import kotlinx.coroutines.delay
import java.text.Normalizer
import java.util.Locale

/** A setting that can be searched for. Its [title] is the one that it has on its [screen], so that it can be shown there. */
class Setting(val screen: Screen, val title: String, val detail: String? = null)

/** Finds the settings that have all words of a query in them, no matter which capitals and accents they are written with. */
object SettingsSearch {
    /** Returns those of [settings] that fit [query]. The ones that have it in their title come first. */
    fun find(query: String, settings: List<Setting>): List<Setting> {
        val words = plain(query).split(' ').filter(String::isNotEmpty)
        if (words.isEmpty()) return emptyList()
        return settings.mapNotNull { setting -> rank(words, setting)?.let { it to setting } }.sortedBy { it.first }.map { it.second }
    }

    private fun rank(words: List<String>, setting: Setting): Int? {
        val title = plain(setting.title)
        val all = title + ' ' + plain(setting.detail.orEmpty())
        return when {
            words.all { " $it" in " $title" } -> 0
            words.all { it in title } -> 1
            words.all { " $it" in " $all" } -> 2
            words.all { it in all } -> 3
            else -> null
        }
    }

    private fun plain(text: String) =
        Normalizer.normalize(text, Normalizer.Form.NFD).replace(MARKS, "").lowercase(Locale.ROOT).replace("ß", "ss")

    private val MARKS = Regex("\\p{Mn}+")
}

/** Everything that the settings have on this phone now. A new setting belongs in here or in [switches]. */
@Composable
private fun allSettings(preferences: Preferences): List<Setting> {
    val context = LocalContext.current
    val resources = LocalResources.current
    val configuration = LocalConfiguration.current
    return remember(resources, configuration) {
        Screen.entries.filter { it.title != 0 && it != Screen.HOME }.map { Setting(it, resources.getString(it.title)) } +
            Language.entries.map { Setting(Screen.LANGUAGES, it.ownName, if (it.speech == null) languageName(context, it.code) else null) } +
            WordPack.entries.map { Setting(Screen.WORD_PACKS, resources.getString(it.title)) } +
            Tool.entries.filter { preferences.toolPlace != ToolPlace.OFF }.map { Setting(Screen.TOOLS, resources.getString(it.title), resources.getString(it.detail)) } +
            switches(preferences, configuration).map { it.read(resources) } +
            Edition.searched.map { it.read(resources) } +
            listOfNotNull(Edition.translationService(context, preferences)?.title).map { service ->
                Setting(Screen.TRANSLATION, resources.getString(R.string.preview_online, service), resources.getString(R.string.preview_online_detail, service))
            }
    }
}

/** The same as a [Setting], as long as the language is not known. */
class SearchedText(private val screen: Screen, @param:StringRes private val title: Int, @param:StringRes private val detail: Int = 0) {
    fun read(resources: Resources) = Setting(screen, resources.getString(title), if (detail == 0) null else resources.getString(detail))
}

private fun switches(preferences: Preferences, configuration: Configuration) = buildList {
    fun add(screen: Screen, vararg texts: Pair<Int, Int>) = texts.mapTo(this) { (title, detail) -> SearchedText(screen, title, detail) }
    add(
        Screen.APPEARANCE,
        R.string.theme to 0,
        R.string.shape to 0,
        R.string.text_size to R.string.text_size_detail,
        R.string.shows_number_row to R.string.shows_number_row_detail,
        R.string.shows_held to R.string.shows_held_detail,
        R.string.shows_popups to R.string.shows_popups_detail,
        R.string.side to R.string.side_detail,
    )
    add(
        Screen.SPACING,
        R.string.fits to 0,
        R.string.row_height to R.string.keys,
        R.string.key_gap to 0,
        R.string.row_gap to 0,
        R.string.edge to R.string.edge_detail,
        R.string.lift to R.string.lift_detail,
    )
    if (preferences.look.let { it.brightness.isDark(configuration) && !it.theme.dark.isGradient }) add(Screen.APPEARANCE, R.string.black to R.string.black_detail)
    if (Look.CAN_HIDE_BAR) add(Screen.APPEARANCE, R.string.hides_bar to R.string.hides_bar_detail)
    if (WideScreen.of(configuration) != null) add(Screen.APPEARANCE, R.string.split to R.string.split_detail)
    if (preferences.languages.size > 1) {
        add(Screen.LANGUAGES, R.string.language_choice to preferences.languageChoice.detail)
        if (preferences.languageChoice != LanguageChoice.PICKED) add(Screen.LANGUAGES, R.string.rank_languages to R.string.language_ladder)
    }
    if (Language.withOwnKeys.count { keys -> preferences.languages.any { it.fitsOn(keys) } } > 1) add(Screen.LANGUAGES, R.string.keep_keys to R.string.keep_keys_detail)
    if (preferences.languages.any { it.speech != null }) add(Screen.LANGUAGES, R.string.speech_preview to R.string.speech_preview_detail)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) add(Screen.LANGUAGES, R.string.app_language to R.string.app_language_name)
    add(
        Screen.TYPING,
        R.string.correct to R.string.correct_detail,
        R.string.next_words to R.string.next_words_detail,
        R.string.rude_words to R.string.rude_words_detail,
        R.string.takes_back to R.string.takes_back_second_detail,
        R.string.mend to R.string.mend_detail,
        R.string.capitalize to R.string.capitalize_detail,
        R.string.choose_marks to R.string.choose_marks_detail,
        R.string.add_commas to R.string.add_commas_detail,
        R.string.double_space to R.string.double_space_detail,
        R.string.show_check to R.string.show_check_detail,
        R.string.spell_checker to R.string.spell_checker_detail,
        R.string.checks_everywhere to R.string.checks_everywhere_detail,
    )
    add(
        Screen.TOOLS,
        R.string.tool_place to R.string.tool_place_strip_detail,
        R.string.offer_clips to R.string.offer_clips_detail,
        R.string.remember_clips to R.string.remember_clips_detail,
    )
    add(Screen.TRANSLATION, R.string.translation_targets to 0)
    add(
        Screen.GESTURES,
        R.string.glide to R.string.glide_detail,
        R.string.glide_on to R.string.glide_on_detail,
        R.string.flick to R.string.flick_detail,
        R.string.slide_space to R.string.slide_space_detail,
        R.string.slide_backspace to R.string.slide_backspace_detail,
        R.string.slide_symbols to R.string.slide_symbols_detail,
    )
    add(
        Screen.TOUCH,
        R.string.vibrate to R.string.vibrate_detail,
        R.string.clicks to R.string.clicks_detail,
        R.string.hold_time to R.string.hold_time_detail,
    )
    add(Screen.ABOUT, R.string.allow_backup to R.string.allow_backup_detail, R.string.source_code to 0)
}

@Composable
fun SearchField(query: String, onChange: (String) -> Unit) = OutlinedTextField(
    value = query,
    onValueChange = onChange,
    placeholder = { Text(stringResource(R.string.search_settings)) },
    leadingIcon = { Icon(painterResource(R.drawable.ic_search), null) },
    trailingIcon = if (query.isEmpty()) null else ({
        IconButton(onClick = { onChange("") }) { Icon(painterResource(R.drawable.ic_remove), stringResource(R.string.search_clear)) }
    }),
    singleLine = true,
    shape = CircleShape,
    modifier = Modifier.fillMaxWidth(),
)

/** The settings that fit [query], and where they are. */
@Composable
fun SearchResults(query: String, preferences: Preferences, onFound: (Setting) -> Unit) {
    val settings = allSettings(preferences)
    val found = remember(query, settings) { SettingsSearch.find(query, settings) }
    val focus = LocalFocusManager.current
    if (found.isEmpty()) return Note(stringResource(R.string.search_nothing, query.trim()))
    Group {
        for (setting in found) {
            val place = setting.screen.takeIf { stringResource(it.title) != setting.title } ?: setting.screen.parent?.takeIf { it != Screen.HOME }
            LinkRow(setting.title, place?.let { stringResource(it.title) }, setting.screen.shownIcon) {
                focus.clearFocus() // closes the keyboard
                onFound(setting)
            }
        }
    }
}

/** The title of the setting that the user came for, or null. */
val LocalSought = compositionLocalOf<String?> { null }

/** Scrolls to the setting called [title] and lights it up for a moment, if the user has searched for it. */
fun Modifier.sought(title: String?): Modifier = composed {
    if (title == null || LocalSought.current != title) return@composed this
    val place = remember { BringIntoViewRequester() }
    val light = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        delay(SETTLE_MS) // the page is still sliding in
        place.bringIntoView()
        light.animateTo(1f)
        delay(LIT_MS) // not a part of the animation, which some people have turned off
        light.animateTo(0f, tween(FADE_MS))
    }
    val color = MaterialTheme.colorScheme.primary
    bringIntoViewRequester(place).drawBehind { drawRoundRect(color, cornerRadius = CornerRadius(12.dp.toPx()), alpha = 0.22f * light.value) }
}

private const val SETTLE_MS = 350L
private const val LIT_MS = 1000L
private const val FADE_MS = 700
