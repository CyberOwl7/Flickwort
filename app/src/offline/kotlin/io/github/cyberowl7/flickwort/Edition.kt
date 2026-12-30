// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import android.content.Context
import android.content.res.AssetFileDescriptor
import androidx.compose.runtime.Composable
import io.github.cyberowl7.flickwort.typing.Language

/**
 * What only one of the two editions does. This is the offline one: it has all languages, and as Android gives it no
 * network, there is nothing to do. The build stops if it asks for a permission, see CheckOffline in build.gradle.kts.
 */
object Edition {
    /** Opens a file with the data of a language, such as `net_de.bin`, or returns null if there is none. */
    fun openData(context: Context, name: String): AssetFileDescriptor? = openAsset(context, name)

    /** Whether the words of [language] are on the phone. */
    @Suppress("UNUSED_PARAMETER")
    fun has(context: Context, language: Language) = true

    /** Called when the keyboard or the settings start. */
    @Suppress("UNUSED_PARAMETER")
    fun start(context: Context) = Unit

    /** What the first page of the settings shows on top. */
    @Suppress("UNUSED_PARAMETER")
    @Composable
    fun News(preferences: Preferences) = Unit

    @Composable
    fun LanguageRow(language: Language, isOn: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) =
        SwitchRow(language.ownName, isOn, enabled = enabled, onChange = onChange)

    /** The settings for updates. */
    @Suppress("UNUSED_PARAMETER")
    @Composable
    fun UpdateSettings(preferences: Preferences) = Unit
}
