// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import android.content.Context
import android.content.res.AssetFileDescriptor
import androidx.compose.runtime.Composable
import io.github.cyberowl7.flickwort.typing.Language
import java.io.InputStream

/**
 * What only one of the two editions does. This is Flickwort (AIO): it has all languages, and as Android gives it no
 * network, there is nothing to do. The build stops if it asks for a permission, see CheckOffline in build.gradle.kts.
 */
object Edition {
    /** Opens a file with the data of a language, such as `net_de.bin`, or returns null if there is none. */
    fun openData(context: Context, name: String): AssetFileDescriptor? = openAsset(context, name)

    /** Whether the words of [language] are on the phone. */
    @Suppress("UNUSED_PARAMETER")
    fun has(context: Context, language: Language) = true

    /** Opens a file for translating, such as `translate_de_en.model`, or returns null if there is none. */
    fun openTranslation(context: Context, name: String): InputStream? = if (name in translations(context)) context.assets.open(name) else null

    /** The languages that the phone can translate, besides English. */
    fun translated(context: Context): List<String> =
        translations(context).mapNotNull { Regex("translate_en_(.+)\\.model").matchEntire(it)?.groupValues?.get(1) }

    private fun translations(context: Context) = context.assets.list("").orEmpty()

    /** The user's service that translates over the network. There is none here. */
    @Suppress("UNUSED_PARAMETER")
    fun translationService(context: Context, preferences: Preferences): TranslationService? = null

    /** Called when the keyboard or the settings start. */
    @Suppress("UNUSED_PARAMETER")
    fun start(context: Context) = Unit

    /** The settings that only this edition has, for the search. */
    val searched = emptyList<SearchedText>()

    /** What the first page of the settings shows on top. */
    @Suppress("UNUSED_PARAMETER")
    @Composable
    fun News(preferences: Preferences) = Unit

    @Composable
    fun LanguageRow(language: Language, isOn: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) =
        SwitchRow(language.ownName, isOn, enabled = enabled, onChange = onChange)

    /** Who translates. */
    @Suppress("UNUSED_PARAMETER")
    @Composable
    fun TranslatorSettings(preferences: Preferences) = Unit

    /** The settings for updates. */
    @Suppress("UNUSED_PARAMETER")
    @Composable
    fun UpdateSettings(preferences: Preferences) = Unit
}
