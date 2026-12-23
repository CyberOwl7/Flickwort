// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.tapling

import android.content.Context
import android.content.res.Configuration
import android.os.LocaleList
import androidx.core.content.edit
import io.github.cyberowl7.tapling.typing.Language

enum class Theme { SYSTEM, LIGHT, DARK }

/** The user's settings. They are readable before the first unlock, because the lock screen needs a keyboard too. */
class Preferences(context: Context) {
    private val stored = context.createDeviceProtectedStorageContext()
        .getSharedPreferences("settings", Context.MODE_PRIVATE)

    var theme: Theme
        get() = Theme.entries.find { it.name == stored.getString("theme", null) } ?: Theme.SYSTEM
        set(value) = stored.edit { putString("theme", value.name) }

    var vibrate: Boolean
        get() = stored.getBoolean("vibrate", true)
        set(value) = stored.edit { putBoolean("vibrate", value) }

    /** Whether a finished word is replaced when Tapling is certain that another one was meant. */
    var corrects: Boolean
        get() = stored.getBoolean("corrects", true)
        set(value) = stored.edit { putBoolean("corrects", value) }

    /** The languages the user types in, never empty. Until they choose, English and the languages of the phone. */
    var languages: List<Language>
        get() {
            val chosen = stored.getString("languages", null)?.split(',')?.let(::languagesOf).orEmpty()
            return chosen.ifEmpty { languagesOf(listOf(Language.ENGLISH.code) + phoneLanguages()) }
        }
        set(value) = stored.edit { putString("languages", value.joinToString(",") { it.code }) }

    /** The one of [languages] that was used last. */
    var language: Language
        get() = languages.let { all -> all.find { it.code == stored.getString("language", null) } ?: all.first() }
        set(value) = stored.edit { putString("language", value.code) }

    private fun languagesOf(codes: List<String>) = Language.entries.filter { it.code in codes }

    private fun phoneLanguages() = LocaleList.getDefault().let { locales -> List(locales.size()) { locales[it].language } }
}

/** Whether to use dark colors under [configuration]. */
fun Theme.isDark(configuration: Configuration) = when (this) {
    Theme.SYSTEM -> configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    Theme.LIGHT -> false
    Theme.DARK -> true
}
