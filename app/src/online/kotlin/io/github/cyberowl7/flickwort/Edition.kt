// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import android.content.Context
import android.content.Intent
import android.content.res.AssetFileDescriptor
import android.provider.Settings
import android.text.format.Formatter
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.net.toUri
import androidx.lifecycle.compose.LifecycleResumeEffect
import io.github.cyberowl7.flickwort.typing.Language

/**
 * What only one of the two editions does. This is the online one: it comes with English, downloads other languages when the
 * user asks for them, and updates itself. Everything that uses the network goes through Network.kt.
 */
object Edition {
    /** Opens a file with the data of a language, such as `net_de.bin`, or returns null if it is not on the phone. */
    fun openData(context: Context, name: String): AssetFileDescriptor? = openAsset(context, name) ?: LanguageStore.of(context).open(name)

    /** Whether the words of [language] are on the phone. */
    fun has(context: Context, language: Language) = LanguageStore.of(context).has(language)

    /** Called when the keyboard or the settings start. */
    fun start(context: Context) = UpdateJob.schedule(context)

    /** What the first page of the settings shows on top. */
    @Composable
    fun News(preferences: Preferences) {
        val store = LanguageStore.of(LocalContext.current)
        val missing = preferences.wantedLanguages.filterNot(store::has)
        val isUpdateReady = CAN_UPDATE && Updater.of(LocalContext.current).state is UpdateState.Ready
        if (missing.isNotEmpty() || isUpdateReady) {
            Group {
                missing.forEach { DownloadRow(store, it) }
                if (isUpdateReady) UpdateRow()
            }
        }
    }

    @Composable
    fun LanguageRow(language: Language, isOn: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
        val store = LanguageStore.of(LocalContext.current)
        when {
            !store.isDownloaded(language) -> SwitchRow(language.ownName, isOn, enabled = enabled, onChange = onChange)
            !store.has(language) -> DownloadRow(store, language)
            else -> {
                SwitchRow(language.ownName, isOn, stringResource(R.string.language_downloaded, sizeOf(store, language)), enabled, onChange = onChange)
                if (!isOn) LinkRow(stringResource(R.string.language_delete, language.ownName)) { store.delete(language) }
            }
        }
    }

    /** The settings for updates. */
    @Composable
    fun UpdateSettings(preferences: Preferences) {
        if (!CAN_UPDATE) return
        val context = LocalContext.current
        var updates by remember { mutableStateOf(preferences.updatesItself) }
        var isAllowed by remember { mutableStateOf(true) }
        LifecycleResumeEffect(Unit) { // the user may come back from Android's settings
            isAllowed = context.packageManager.canRequestPackageInstalls()
            onPauseOrDispose {}
        }
        Group(stringResource(R.string.updates)) {
            val detail = if (Updater.CAN_INSTALL_ALONE) R.string.updates_itself_detail else R.string.updates_itself_detail_old
            SwitchRow(stringResource(R.string.updates_itself), updates, stringResource(detail)) {
                updates = it
                preferences.updatesItself = it
                UpdateJob.schedule(context)
            }
            if (updates && !isAllowed && Updater.CAN_INSTALL_ALONE) {
                LinkRow(stringResource(R.string.updates_allow), stringResource(R.string.updates_allow_detail)) {
                    val page = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, "package:${context.packageName}".toUri())
                    runCatching { context.startActivity(page) }
                }
            }
            UpdateRow()
        }
    }

    /** Looks for an update, or installs the one that was found. */
    @Composable
    private fun UpdateRow() {
        val updater = Updater.of(LocalContext.current)
        val state = updater.state
        val title = if (state is UpdateState.Ready) stringResource(R.string.update_ready, state.version) else stringResource(R.string.update_look)
        val detail = when (state) {
            UpdateState.Unknown -> null
            UpdateState.Looking -> stringResource(R.string.update_looking)
            is UpdateState.Loading -> stringResource(R.string.downloading, state.percent)
            is UpdateState.Ready -> stringResource(R.string.update_ready_detail)
            UpdateState.Newest -> stringResource(R.string.update_newest)
            UpdateState.Failed -> stringResource(R.string.download_failed)
        }
        LinkRow(title, detail) { if (state is UpdateState.Ready) updater.installNow() else updater.look() }
    }

    @Composable
    private fun DownloadRow(store: LanguageStore, language: Language) {
        val detail = when (val state = store.downloads[language]) {
            null -> stringResource(R.string.language_missing, sizeOf(store, language))
            is DownloadState.Loading -> stringResource(R.string.downloading, state.percent)
            DownloadState.Failed -> stringResource(R.string.download_failed)
        }
        LinkRow(stringResource(R.string.language_download, language.ownName), detail) { store.download(language) }
    }

    @Composable
    private fun sizeOf(store: LanguageStore, language: Language) =
        Formatter.formatShortFileSize(LocalContext.current, store.downloadSize(language))

    /** Previews have no version numbers that count up. */
    val CAN_UPDATE = BuildConfig.BUILD_TYPE == "release"
}
