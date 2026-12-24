// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.tapling

import android.content.Context
import android.content.res.Configuration
import androidx.core.content.edit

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
}

/** Whether to use dark colors under [configuration]. */
fun Theme.isDark(configuration: Configuration) = when (this) {
    Theme.SYSTEM -> configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    Theme.LIGHT -> false
    Theme.DARK -> true
}
