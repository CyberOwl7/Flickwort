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
import java.io.InputStream

/**
 * What only one of the two editions does. This is the regular Flickwort: it comes with English, downloads other languages
 * when the user asks for them, updates itself, and can translate with a service that the user has a key for. Everything
 * that uses the network goes through Network.kt.
 */
object Edition {
    /** Opens a file with the data of a language, such as `net_de.bin`, or returns null if it is not on the phone. */
    fun openData(context: Context, name: String): AssetFileDescriptor? = openAsset(context, name) ?: LanguageStore.of(context).open(name)

    /** Whether the words of [language] are on the phone. */
    fun has(context: Context, language: Language) = LanguageStore.of(context).has(language)

    /** Called when the keyboard or the settings start. */
    fun start(context: Context) = UpdateJob.schedule(context)

    /** The settings that only this edition has, for the search. */
    val searched
        get() = listOfNotNull(
            SearchedText(Screen.ABOUT, R.string.updates, R.string.updates_itself_detail).takeIf { CAN_UPDATE },
            SearchedText(Screen.TRANSLATION, R.string.translator, R.string.translator_detail),
            SearchedText(Screen.TRANSLATION, R.string.translate_downloads, R.string.translate_downloads_detail),
        )

    /** What the first page of the settings shows on top. */
    @Composable
    fun News(preferences: Preferences) {
        val store = LanguageStore.of(LocalContext.current)
        val missing = preferences.wantedLanguages.filterNot(store::has).mapNotNull(store::pack)
        val isUpdateReady = CAN_UPDATE && Updater.of(LocalContext.current).state is UpdateState.Ready
        if (missing.isNotEmpty() || isUpdateReady) {
            Group {
                missing.forEach { DownloadRow(store, it, it.language?.ownName.orEmpty()) }
                if (isUpdateReady) UpdateRow()
            }
        }
    }

    @Composable
    fun LanguageRow(language: Language, isOn: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
        val store = LanguageStore.of(LocalContext.current)
        val pack = store.pack(language)
        when {
            pack == null -> SwitchRow(language.ownName, isOn, enabled = enabled, onChange = onChange)
            !store.has(pack) -> DownloadRow(store, pack, language.ownName)
            else -> {
                SwitchRow(language.ownName, isOn, stringResource(R.string.language_downloaded, sizeOf(pack)), enabled, onChange = onChange)
                if (!isOn) LinkRow(stringResource(R.string.language_delete, language.ownName)) { store.delete(pack) }
            }
        }
    }

    /** Opens a file for translating, such as `translate_de_en.model`, or returns null if it is not on the phone. */
    fun openTranslation(context: Context, name: String): InputStream? = LanguageStore.of(context).find(name)?.inputStream()

    /** The languages that the phone can translate, besides English. */
    fun translated(context: Context): List<String> =
        LanguageStore.of(context).let { store -> store.translations.filter(store::has).mapNotNull { it.translated } }

    /** The user's service that translates over the network, or null if they have none. */
    fun translationService(context: Context, preferences: Preferences): TranslationService? {
        val service = OnlineService.entries.find { it.name == preferences.translationService } ?: return null
        return TranslationKeys.of(context)[service]?.let { OnlineTranslator(service, it) }
    }

    /** Who translates, and what the phone needs for that. */
    @Composable
    fun TranslatorSettings(preferences: Preferences) {
        TranslationServices(preferences)
        val store = LanguageStore.of(LocalContext.current)
        Group(stringResource(R.string.translate_downloads)) {
            for (pack in store.translations) {
                val name = languageName(LocalContext.current, pack.translated.orEmpty())
                if (store.has(pack)) {
                    LinkRow(stringResource(R.string.language_delete, name), stringResource(R.string.language_downloaded, sizeOf(pack))) {
                        store.delete(pack)
                    }
                } else {
                    DownloadRow(store, pack, name)
                }
            }
        }
        Note(stringResource(R.string.translate_downloads_detail))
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
    private fun DownloadRow(store: LanguageStore, pack: LanguagePack, name: String) {
        val detail = when (val state = store.downloads[pack]) {
            null -> stringResource(R.string.language_missing, sizeOf(pack))
            is DownloadState.Loading -> stringResource(R.string.downloading, state.percent)
            DownloadState.Failed -> stringResource(R.string.download_failed)
        }
        LinkRow(stringResource(R.string.language_download, name), detail) { store.download(pack) }
    }

    @Composable
    private fun sizeOf(pack: LanguagePack) = Formatter.formatShortFileSize(LocalContext.current, pack.downloadSize)

    /** Previews have no version numbers that count up. */
    val CAN_UPDATE = BuildConfig.BUILD_TYPE == "release"
}
