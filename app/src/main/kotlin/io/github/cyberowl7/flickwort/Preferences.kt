// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import androidx.annotation.StringRes
import androidx.core.content.edit
import io.github.cyberowl7.flickwort.typing.Gestures
import io.github.cyberowl7.flickwort.typing.Language
import io.github.cyberowl7.flickwort.typing.TakesBack
import java.util.Locale
import kotlin.properties.ReadWriteProperty
import kotlin.reflect.KProperty

enum class Brightness { SYSTEM, LIGHT, DARK }

/** How long to hold a key for what it does then. */
enum class HoldTime(val ms: Long, @param:StringRes val title: Int) {
    SHORT(220, R.string.hold_time_short),
    NORMAL(350, R.string.hold_time_normal),
    LONG(550, R.string.hold_time_long),

    /** For people whose fingers need a while to leave a key. */
    LONGEST(1000, R.string.hold_time_longest),
}

/** How large the letters on the keys and the words above them are, as [scale] times the usual size. */
enum class TextSize(private val scale: Float?, @param:StringRes val title: Int) {
    PHONE(null, R.string.text_size_phone),
    NORMAL(1f, R.string.text_size_normal),
    LARGE(1.25f, R.string.text_size_large),
    LARGEST(1.5f, R.string.text_size_largest);

    /** @param phoneScale the size of text in all apps that the user chose in Android's settings */
    fun scale(phoneScale: Float) = scale ?: phoneScale.coerceIn(1f, 1.5f)
}

/** Which side of the screen the keys are on. With [LEFT] and [RIGHT] they are narrower, so that one thumb reaches them all. */
enum class Side { BOTH, LEFT, RIGHT }

/** The screens that are wide enough for keys in two halves. Whether to split them is remembered for each. */
enum class WideScreen {
    PHONE_SIDEWAYS,

    // tablets and unfolded phones
    LARGE_UPRIGHT,
    LARGE_SIDEWAYS;

    companion object {
        /** The least width of the keyboard for two halves, in dp. */
        const val LEAST_WIDTH = 560

        /** The current screen, or null if it is a phone that is upright or folded. */
        fun of(configuration: Configuration): WideScreen? {
            val isSideways = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
            return when {
                configuration.smallestScreenWidthDp >= LEAST_WIDTH -> if (isSideways) LARGE_SIDEWAYS else LARGE_UPRIGHT
                isSideways -> PHONE_SIDEWAYS
                else -> null
            }
        }
    }
}

/** Which language to expect, for people who type in several. */
enum class LanguageChoice(@param:StringRes val title: Int, @param:StringRes val detail: Int) {
    /** The one that the text turns out to be in, until the keyboard closes or the user picks another one. */
    FOUND(R.string.language_found, R.string.language_found_detail),

    /** All of them, for every word. */
    MIXED(R.string.language_mixed, R.string.language_mixed_detail),

    /** The one that the user has picked with the language key. */
    PICKED(R.string.language_picked, R.string.language_picked_detail),
}

/** Everything about how the keyboard looks. */
data class Look(
    val brightness: Brightness = Brightness.SYSTEM,
    val theme: KeyboardTheme = KeyboardTheme.SAPLING,
    val shape: KeyShape = KeyShape.SOFT,
    /** Whether dark themes have a pure black background. */
    val isBlack: Boolean = true,
    /** The height of a row of keys in dp, while the phone is upright. One of [ROW_HEIGHTS]. */
    val rowHeight: Int = 58,
    /** The space between two keys next to each other, in dp. One of [KEY_GAPS]. Only what is drawn: a tap there is for the closest key. */
    val keyGap: Int = 5,
    /** The same between two rows. One of [ROW_GAPS]. */
    val rowGap: Int = 8,
    /** The space that the keys leave at the sides of the screen, in dp. One of [EDGES]. */
    val edge: Int = 0,
    /** How much further up the keys are, in dp. One of [LIFTS]. */
    val lift: Int = 0,
    val textSize: TextSize = TextSize.PHONE,
    /** Whether the keys show what they type when they are held. */
    val showsHeld: Boolean = true,
    /** Whether a large copy of the pressed letter is shown. */
    val showsPopups: Boolean = true,
    /** Whether there is always a row of digits above the letters. */
    val showsNumberRow: Boolean = false,
    /** Whether to hide the bar that Android puts below the keys, with an arrow and a button to switch keyboards. */
    val hidesBar: Boolean = false,
    /** Where the keys are while the phone is upright. */
    val side: Side = Side.BOTH,
) {
    fun palette(context: Context, isDark: Boolean) = theme.palette(context, isDark).let { if (isDark && isBlack) it.onBlack() else it }

    companion object {
        /** Before Android 15, keyboards can't hide it. */
        val CAN_HIDE_BAR = Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM

        val ROW_HEIGHTS = 46..82 step 4
        val KEY_GAPS = 1..11 step 2
        val ROW_GAPS = 2..16 step 2
        val EDGES = 0..32 step 4
        val LIFTS = 0..64 step 8

        /** The most of the height of the screen that the keyboard takes, so that people see what they write. */
        private const val MOST_OF_SCREEN = 0.65f

        /**
         * Returns the height of a row that is [wanted], or less if [rows] of them and the [rest] of the keyboard are too much
         * for a low [screen]. All are in the same unit.
         */
        fun fittingRow(wanted: Float, rows: Float, rest: Float, screen: Float) =
            minOf(wanted, (screen * MOST_OF_SCREEN - rest).coerceAtLeast(0f) / rows)
    }
}

/** The user's settings. They are readable before the first unlock, because the lock screen needs a keyboard too. */
class Preferences(private val context: Context) {
    private val stored = context.createDeviceProtectedStorageContext()
        .getSharedPreferences("settings", Context.MODE_PRIVATE)

    private val listeners = HashMap<() -> Unit, SharedPreferences.OnSharedPreferenceChangeListener>()

    /** Calls [listener] whenever a setting changes, until [stopListening]. */
    fun listen(listener: () -> Unit) {
        // Android itself only keeps a weak reference
        val forAndroid = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> listener() }
        listeners[listener] = forAndroid
        stored.registerOnSharedPreferenceChangeListener(forAndroid)
    }

    fun stopListening(listener: () -> Unit) {
        listeners.remove(listener)?.let(stored::unregisterOnSharedPreferenceChangeListener)
    }

    var look: Look
        get() = Look().let { default ->
            Look(
                brightness = choice("theme", default.brightness),
                theme = choice("colors", default.theme).takeIf { it in KeyboardTheme.available } ?: default.theme,
                shape = choice("shape", default.shape),
                isBlack = stored.getBoolean("black_background", default.isBlack),
                rowHeight = rowHeight() ?: default.rowHeight,
                keyGap = number("key_gap", Look.KEY_GAPS, default.keyGap),
                rowGap = number("row_gap", Look.ROW_GAPS, default.rowGap),
                edge = number("edge", Look.EDGES, default.edge),
                lift = number("lift", Look.LIFTS, default.lift),
                textSize = choice("text_size", default.textSize),
                showsHeld = stored.getBoolean("shows_held", default.showsHeld),
                showsPopups = stored.getBoolean("shows_popups", default.showsPopups),
                showsNumberRow = stored.getBoolean("shows_number_row", default.showsNumberRow),
                hidesBar = stored.getBoolean("hides_bar", default.hidesBar),
                side = choice("side", default.side),
            )
        }
        set(value) = stored.edit {
            putString("theme", value.brightness.name)
            putString("colors", value.theme.name)
            putString("shape", value.shape.name)
            putBoolean("black_background", value.isBlack)
            // the default is not stored, so that it can change
            remove(OLD_ROW_HEIGHT)
            if (value.rowHeight == Look().rowHeight) remove(ROW_HEIGHT) else putInt(ROW_HEIGHT, value.rowHeight)
            putInt("key_gap", value.keyGap)
            putInt("row_gap", value.rowGap)
            putInt("edge", value.edge)
            putInt("lift", value.lift)
            putString("text_size", value.textSize.name)
            putBoolean("shows_held", value.showsHeld)
            putBoolean("shows_popups", value.showsPopups)
            putBoolean("shows_number_row", value.showsNumberRow)
            putBoolean("hides_bar", value.hidesBar)
            putString("side", value.side.name)
            if (value.side != Side.BOTH) putString("last_side", value.side.name)
        }

    /** Whether the keys are in two halves on [screen]. */
    fun isSplit(screen: WideScreen?) = screen != null && stored.getBoolean(splitName(screen), false)

    fun setSplit(screen: WideScreen, isSplit: Boolean) = stored.edit { putBoolean(splitName(screen), isSplit) }

    private fun splitName(screen: WideScreen) = "split_" + screen.name.lowercase(Locale.ROOT)

    /** The side where the keys were last while they were only on one. */
    val lastSide: Side
        get() = choice("last_side", Side.RIGHT)

    /** The height that the user chose, or null. Earlier versions also stored their default, along with every other choice. */
    private fun rowHeight() = stored.getInt(ROW_HEIGHT, stored.getInt(OLD_ROW_HEIGHT, OLD_DEFAULT_ROW_HEIGHT))
        .takeIf { it in Look.ROW_HEIGHTS && (stored.contains(ROW_HEIGHT) || it != OLD_DEFAULT_ROW_HEIGHT) }

    var vibrate by Switch("vibrate", true)

    /** Whether key presses make a sound. */
    var clicks by Switch("clicks", false)

    var holdTime: HoldTime
        get() = choice("hold_time", HoldTime.NORMAL)
        set(value) = stored.edit { putString("hold_time", value.name) }

    /** What sliding fingers do. All gestures but the experimental one are on until the user turns them off. */
    var gestures: Gestures
        get() = Gestures(
            glides = stored.getBoolean("glides", true),
            glidesOn = stored.getBoolean("glides_on", false),
            flicks = stored.getBoolean("flicks", true),
            movesCursor = stored.getBoolean("moves_cursor", true),
            deletesWords = stored.getBoolean("deletes_words", true),
            opensNumberPad = stored.getBoolean("opens_number_pad", true),
        )
        set(value) = stored.edit {
            putBoolean("glides", value.glides)
            putBoolean("glides_on", value.glidesOn)
            putBoolean("flicks", value.flicks)
            putBoolean("moves_cursor", value.movesCursor)
            putBoolean("deletes_words", value.deletesWords)
            putBoolean("opens_number_pad", value.opensNumberPad)
        }

    /** Whether sentences start with a capital by themselves, where the text field wants that. */
    var capitalizes by Switch("capitalizes", true)

    /** Whether two quick spaces after a word make a period. */
    var doubleSpacePeriod by Switch("double_space_period", true)

    /** Whether a period behind a question becomes a question mark. */
    var choosesMarks by Switch("chooses_marks", true)

    /** Whether to add commas where they are certainly missing. */
    var addsCommas by Switch("adds_commas", true)

    /** Whether to change words that turn out to be certainly wrong once more of the sentence is there. */
    var mendsSentences by Switch("mends_sentences", true)

    /** Whether there is a button above the keys that checks the whole text. */
    var showsCheck by Switch("shows_check", true)

    /** Whether a finished word is replaced when Flickwort is certain that another one was meant. */
    var corrects by Switch("corrects", true)

    /** When backspace brings back what was typed, after Flickwort has changed a word. */
    var takesBack: TakesBack
        get() = choice("takes_back", TakesBack.SECOND_PRESS)
        set(value) = stored.edit { putString("takes_back", value.name) }

    /** Whether swear words and other rude ones are treated like all others. If not, they are only left alone when typed. */
    var allowsRudeWords by Switch("allows_rude_words", true)

    /** Whether to offer words before anything is typed for them, and to learn from what the user writes. */
    var offersNext by Switch("offers_next", true)

    /** Whether to write down which words were wrong. Off until the user wants it, because these are words that they wrote. */
    var keepsReport by Switch("keeps_report", false)

    /** Whether the keyboard counts the mistakes while the user writes, also in apps that no spell checker works in. */
    var checksEverywhere by Switch("checks_everywhere", false)

    /** Whether a text that was just copied is offered above the keys. */
    var offersClips by Switch("offers_clips", true)

    /** Whether the texts that were copied in the last hour can still be pasted, and not only the latest. */
    var remembersClips by Switch("remembers_clips", true)

    /** Where the tools for selecting, copying and pasting are. */
    var toolPlace: ToolPlace
        get() = choice("tool_place", ToolPlace.STRIP)
        set(value) = stored.edit { putString("tool_place", value.name) }

    /** The tools that the user wants to see. The others are stored, so that new ones show up. */
    var tools: List<Tool>
        get() = stored.getString("hidden_tools", null)?.split(',').orEmpty().let { hidden -> Tool.entries.filter { it.name !in hidden } }
        set(value) = stored.edit { putString("hidden_tools", (Tool.entries - value.toSet()).joinToString(",") { it.name }) }

    /** The languages that the user wants to translate into, as ISO 639 codes. Until they choose, the ones that Flickwort knows and those of the phone. */
    var translationTargets: List<String>
        get() = stored.getString("translation_targets", null)?.split(',') ?: (Language.entries.filter { it.speech == null }.map { it.code } + phoneLanguages()).distinct()
        set(value) = stored.edit { putString("translation_targets", value.joinToString(",")) }

    /** The ones that they have picked, the last one first. */
    var recentTargets: List<String>
        get() = stored.getString("recent_targets", null)?.split(',').orEmpty()
        set(value) = stored.edit { putString("recent_targets", value.take(MOST_RECENT).joinToString(",")) }

    /** The service that translates over the network, if the user has set up one. Only for the online edition. */
    var translationService: String?
        get() = stored.getString("translation_service", null)
        set(value) = stored.edit { putString("translation_service", value) }

    /** Whether that one is used now, and not the phone. */
    var translatesOnline by Switch("translates_online", true)

    /** What the preview of the text was last turned into, or null if the user has never chosen that. */
    var previewChoice: PreviewChoice?
        get() = stored.getString("preview_choice", null)?.let(PreviewChoice::of)
        set(value) = stored.edit { putString("preview_choice", value?.toString()) }

    /** Whether the user's translation service gets the text while they type, for the preview. */
    var previewsOnline by Switch("previews_online", false)

    /** Whether the languages that are only for fun are typed normally, and shown above the keys first. */
    var previewsSpeech by Switch("previews_speech", true)

    /** The skin tone of all emojis that have one, from 1 to 5, or 0 for yellow. */
    var emojiTone: Int
        get() = stored.getInt("emoji_tone", 0)
        set(value) = stored.edit { putInt("emoji_tone", value) }

    /** Whether Android may copy the learned words and these settings into backups and to a new phone. */
    var allowsBackup by Switch("allows_backup", false)

    /**
     * The languages the user types in, never empty. Until they choose, English and the languages of the phone, as far as
     * their words are here.
     */
    var languages: List<Language>
        get() = chosenLanguages().ifEmpty { wantedLanguages.filter { Edition.has(context, it) } }
        set(value) = stored.edit { putString("languages", value.joinToString(",") { it.code }) }

    /** The same with those whose words have to be downloaded first. */
    val wantedLanguages: List<Language>
        get() = chosenLanguages().ifEmpty { languagesOf(listOf(Language.ENGLISH.code) + phoneLanguages()) }

    private fun chosenLanguages() = stored.getString("languages", null)?.split(',')?.let(::languagesOf).orEmpty()

    /** Makes everyone who listens look for the words of their languages again. */
    fun onLanguagesDownloaded() = stored.edit { putLong("languages_downloaded", System.currentTimeMillis()) }

    /** Whether to look for new versions. Only for the online edition. */
    var updatesItself by Switch("updates_itself", true)

    /** The word packs that are turned on for [language]. */
    fun packs(language: Language): Set<WordPack> {
        val chosen = stored.getString("packs_${language.code}", null)?.split(',').orEmpty()
        return WordPack.entries.filterTo(mutableSetOf()) { it.name in chosen }
    }

    fun setPacks(language: Language, packs: Set<WordPack>) =
        stored.edit { putString("packs_${language.code}", packs.joinToString(",") { it.name }) }

    /** Whether the user prefers the first ones of [ladder], so that the others need clearer signs. */
    var ranksLanguages by Switch("ranks_languages", false)

    /** The same as [languages], in the order that the user prefers them. Until they sort them, the last one they used is first. */
    var ladder: List<Language>
        get() {
            val order = stored.getString("language_ladder", null)?.split(',') ?: listOf(language.code)
            return languages.sortedBy { language -> order.indexOf(language.code).let { if (it < 0) order.size else it } }
        }
        set(value) = stored.edit { putString("language_ladder", value.joinToString(",") { it.code }) }

    /** How to tell which of [languages] a word is in. */
    var languageChoice: LanguageChoice
        // this used to be a switch, which people turned off to use only the key
        get() = choice("language_choice", if (stored.getBoolean("mixes_languages", true)) LanguageChoice.FOUND else LanguageChoice.PICKED)
        set(value) = stored.edit { putString("language_choice", value.name) }

    /** The one of [languages] that was used last. */
    var language: Language
        get() = lastLanguage ?: languages.first()
        set(value) = stored.edit { putString("language", value.code) }

    /** The same, or null as long as the user has never switched. */
    val lastLanguage: Language?
        get() = stored.getString("language", null)?.let(Language::of)?.takeIf { it in languages }

    /** Whether the keys stay the same in all languages that can be typed on them. */
    var keepsKeys by Switch("keeps_keys", false)

    /** The language whose keys stay then, one of [Language.withOwnKeys]. */
    var keptKeys: Language
        get() = stored.getString("kept_keys", null)?.let(Language::of)?.takeIf { it in Language.withOwnKeys } ?: Language.ENGLISH
        set(value) = stored.edit { putString("kept_keys", value.code) }

    /** The language whose keys to show for [language]. */
    fun keysFor(language: Language) = keptKeys.takeIf { keepsKeys && language.fitsOn(it) } ?: language

    /** A setting that is on or off, stored under a [name]. */
    private inner class Switch(private val name: String, private val default: Boolean) : ReadWriteProperty<Preferences, Boolean> {
        override fun getValue(thisRef: Preferences, property: KProperty<*>) = stored.getBoolean(name, default)
        override fun setValue(thisRef: Preferences, property: KProperty<*>, value: Boolean) = stored.edit { putBoolean(name, value) }
    }

    private fun number(name: String, range: IntProgression, default: Int) = stored.getInt(name, default).takeIf { it in range } ?: default

    private inline fun <reified T : Enum<T>> choice(name: String, default: T) =
        enumValues<T>().find { it.name == stored.getString(name, null) } ?: default

    private fun languagesOf(codes: List<String>) = Language.entries.filter { it.code in codes }

    private fun phoneLanguages() = LocaleList.getDefault().let { locales -> List(locales.size()) { locales[it].language } }

    private companion object {
        const val ROW_HEIGHT = "chosen_row_height"
        const val OLD_ROW_HEIGHT = "row_height"
        const val OLD_DEFAULT_ROW_HEIGHT = 54
        const val MOST_RECENT = 5
    }
}

/** Whether to use dark colors under [configuration]. */
fun Brightness.isDark(configuration: Configuration) = when (this) {
    Brightness.SYSTEM -> configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    Brightness.LIGHT -> false
    Brightness.DARK -> true
}
