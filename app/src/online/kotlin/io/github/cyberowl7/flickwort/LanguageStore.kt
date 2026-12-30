// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.AssetFileDescriptor
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.setValue
import io.github.cyberowl7.flickwort.typing.Language
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.util.concurrent.Executors

sealed interface DownloadState {
    data class Loading(val percent: Int) : DownloadState
    data object Failed : DownloadState
}

/** The languages that are not in the app: downloads them and keeps them. */
class LanguageStore private constructor(context: Context) {
    private val preferences = Preferences(context)
    private val mainThread = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val packs = readLanguagePacks(context.assets.open("languages.txt").use { it.reader().readText() })

    // like the settings, it has to be readable before the first unlock, and there is nothing private in it
    private val folder = LanguageFolder(File(context.createDeviceProtectedStorageContext().noBackupFilesDir, "languages"))

    /** The downloads that go on or have failed. Only for the main thread. */
    val downloads = mutableStateMapOf<Language, DownloadState>()

    /** Changes with the files, so that pages that ask for them are drawn again. */
    private var changes by mutableIntStateOf(0)

    private fun pack(language: Language) = packs.find { it.language == language }

    /** Whether [language] has to be downloaded, or was. */
    fun isDownloaded(language: Language) = pack(language) != null

    fun has(language: Language): Boolean {
        changes
        return pack(language)?.let(folder::has) ?: true
    }

    fun downloadSize(language: Language) = pack(language)?.downloadSize ?: 0

    fun open(name: String): AssetFileDescriptor? {
        val file = packs.firstNotNullOfOrNull { pack -> pack.files.find { it.name == name } }?.let(folder::find) ?: return null
        return try {
            AssetFileDescriptor(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY), 0, file.length())
        } catch (_: FileNotFoundException) {
            null // it was just deleted
        }
    }

    /** Downloads [language] and turns it on. */
    fun download(language: Language) {
        if (downloads[language] is DownloadState.Loading) return
        downloads[language] = DownloadState.Loading(0)
        worker.execute {
            val works = fetch(pack(language) ?: return@execute, TAG, FILE_PREFIX) { percent ->
                mainThread.post { downloads[language] = DownloadState.Loading(percent) }
            }
            mainThread.post {
                if (works) {
                    downloads -= language
                    changes++
                    preferences.languages = Language.entries.filter { it == language || it in preferences.languages }
                    preferences.onLanguagesDownloaded()
                } else {
                    downloads[language] = DownloadState.Failed
                }
            }
        }
    }

    fun delete(language: Language) = worker.execute {
        synchronized(folder) { folder.keepOnly(packs.filter { it.language != language }) }
        mainThread.post { changes++ }
    }

    /**
     * Downloads the languages that the user has turned on but that are not here, for example on a new phone. Waits until
     * that is done, and returns whether they are all here.
     */
    fun fetchMissing(): Boolean {
        val missing = preferences.languages.mapNotNull(::pack).filterNot(folder::has)
        if (missing.isEmpty()) return true
        val works = missing.map { fetch(it, TAG, FILE_PREFIX) }.all { it }
        mainThread.post {
            changes++
            preferences.onLanguagesDownloaded()
        }
        return works
    }

    /** The same for the version of the app that has [list], so that all languages are there when it is installed. */
    fun fetchFor(list: String, tag: String, prefix: String): Boolean {
        val inUse = preferences.languages + packs.filter(folder::has).map { it.language }
        return readLanguagePacks(list).filter { it.language in inUse && !folder.has(it) }.all { fetch(it, tag, prefix) }
    }

    /** Deletes what belongs to other versions of the app. */
    fun cleanUp() = synchronized(folder) { folder.keepOnly(packs) }

    /** Returns whether it worked. Only one at a time, because the user can ask for what a job is downloading. */
    private fun fetch(pack: LanguagePack, tag: String, prefix: String, onProgress: (Int) -> Unit = {}): Boolean = try {
        synchronized(folder) {
            if (!folder.has(pack)) Network.download(tag, prefix + pack.fileName, onProgress) { folder.unpack(pack, it) }
        }
        true
    } catch (error: IOException) {
        Log.e("Flickwort", "can't download ${pack.fileName}", error)
        false
    }

    companion object {
        // where the build's own downloads are, see scripts/_version.ps1 and .github/workflows/build.yml
        private val IS_RELEASE = BuildConfig.BUILD_TYPE == "release"
        private val TAG = if (IS_RELEASE) releaseTag(BuildConfig.VERSION_NAME) else "preview"
        private val FILE_PREFIX = if (IS_RELEASE) releasePrefix(BuildConfig.VERSION_NAME) else "flickwort-preview-"

        @SuppressLint("StaticFieldLeak") // it is the application's context
        private var store: LanguageStore? = null

        @Synchronized
        fun of(context: Context) = store ?: LanguageStore(context.applicationContext).also { store = it }
    }
}
