// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.IntentCompat
import androidx.core.content.pm.PackageInfoCompat
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors
import java.util.zip.ZipFile
import org.json.JSONException
import org.json.JSONObject

sealed interface UpdateState {
    data object Unknown : UpdateState
    data object Looking : UpdateState
    data class Loading(val percent: Int) : UpdateState

    /** It only has to be installed. */
    data class Ready(val version: String) : UpdateState
    data object Newest : UpdateState
    data object Failed : UpdateState
}

/** Finds, downloads and installs new versions of Flickwort. */
class Updater private constructor(private val context: Context) {
    private val packages = context.packageManager
    private val mainThread = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val folder = File(context.createDeviceProtectedStorageContext().noBackupFilesDir, "update")

    /** Only changes on the main thread. */
    var state by mutableStateOf<UpdateState>(UpdateState.Unknown)
        private set

    init {
        worker.execute {
            val ready = findReady()
            if (ready == null) {
                // what was downloaded for this version is in use by now, and the rest is of no use any more
                folder.deleteRecursively()
                LanguageStore.of(context).cleanUp()
            } else {
                show(UpdateState.Ready(ready.versionName.orEmpty()))
            }
        }
    }

    /** Looks for a new version because the user wants to know. */
    fun look() {
        if (state is UpdateState.Looking || state is UpdateState.Loading) return
        state = UpdateState.Looking
        worker.execute(::prepare)
    }

    /** Installs the update that is ready. Android asks the user first, unless it knows by now that they want that. */
    fun installNow() = worker.execute { install(isUserThere = true) }

    /**
     * Looks for a new version and installs it if that takes no answer from the user, and if it still [mayInstall] then.
     * Calls [then] when it is done.
     */
    fun updateAlone(mayInstall: () -> Boolean, then: () -> Unit) = worker.execute {
        try {
            if (prepare() && CAN_INSTALL_ALONE && packages.canRequestPackageInstalls() && mayInstall()) install(isUserThere = false)
        } finally {
            then()
        }
    }

    /** Downloads the newest version unless it is here. Returns whether there is one to install. */
    private fun prepare(): Boolean {
        try {
            val release = JSONObject(Network.latestRelease())
            val tag = release.getString("tag_name")
            val version = tag.removePrefix("v")
            val prefix = releasePrefix(version)
            val files = release.getJSONArray("assets").let { all -> List(all.length()) { all.getJSONObject(it).getString("name") } }
            // the release may still be on its way to GitHub
            if (!isNewer(tag, BuildConfig.VERSION_NAME) || releaseApk(version) !in files) {
                show(UpdateState.Newest)
                return false
            }
            if (findReady()?.versionName != version) {
                folder.deleteRecursively()
                if (!folder.mkdirs()) throw IOException("no folder for the update")
                val part = File(folder, "part")
                Network.download(tag, releaseApk(version), { show(UpdateState.Loading(it)) }) { from ->
                    part.outputStream().use(from::copyTo)
                }
                if (!part.renameTo(apk)) throw IOException("the update can't be stored")
                if (findReady() == null) throw IOException("this is no update of this app")
            }
            val languages = ZipFile(apk).use { zip ->
                val list = zip.getEntry("assets/languages.txt") ?: throw IOException("the update has no list of languages")
                zip.getInputStream(list).reader().readText()
            }
            if (!LanguageStore.of(context).fetchFor(languages, tag, prefix)) throw IOException("the update's languages are missing")
            show(UpdateState.Ready(version))
            return true
        } catch (error: IOException) {
            Log.e(LOG, "no update", error)
        } catch (error: JSONException) {
            Log.e(LOG, "no update", error)
        } catch (error: RuntimeException) { // such as a file that can't be read as an app
            Log.e(LOG, "no update", error)
        }
        show(UpdateState.Failed)
        return false
    }

    private val apk get() = File(folder, "Flickwort.apk")

    /** The downloaded app, if it is newer than this one and by the same people. Android checks that again when it installs it. */
    private fun findReady(): PackageInfo? {
        if (!apk.exists()) return null
        // Android 10 and 13 only read who has signed a file if they are asked in the old way too
        @Suppress("DEPRECATION")
        val flags = PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_SIGNATURES
        val found = packages.getPackageArchiveInfo(apk.path, flags) ?: return null
        val own = packages.getPackageInfo(context.packageName, flags)
        return found.takeIf {
            it.packageName == own.packageName && signers(it).isNotEmpty() && signers(it) == signers(own) &&
                PackageInfoCompat.getLongVersionCode(it) > PackageInfoCompat.getLongVersionCode(own)
        }
    }

    private fun signers(info: PackageInfo) = info.signingInfo?.apkContentsSigners.orEmpty().toSet()

    private fun install(isUserThere: Boolean) {
        if (findReady() == null) return show(UpdateState.Failed)
        val installer = packages.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(context.packageName)
        params.setSize(apk.length())
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        try {
            val id = installer.createSession(params)
            try {
                installer.openSession(id).use { session ->
                    session.openWrite("Flickwort.apk", 0, apk.length()).use { to ->
                        apk.inputStream().use { it.copyTo(to) }
                        session.fsync(to)
                    }
                    // Android adds the result to it, so it can't be immutable
                    val mutable = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
                    val answer = Intent(context, Answer::class.java).putExtra(IS_USER_THERE, isUserThere)
                    session.commit(PendingIntent.getBroadcast(context, id, answer, mutable or PendingIntent.FLAG_UPDATE_CURRENT).intentSender)
                }
            } catch (error: Exception) {
                runCatching { installer.abandonSession(id) }
                throw error
            }
        } catch (error: IOException) {
            Log.e(LOG, "can't install the update", error)
            show(UpdateState.Failed)
        } catch (error: RuntimeException) {
            // the phone's owner can forbid installing, and some phones have their own rules. Typing has to go on
            Log.e(LOG, "the phone doesn't let the update in", error)
            show(UpdateState.Failed)
        }
    }

    private fun show(new: UpdateState) {
        mainThread.post { state = new }
    }

    /** Hears from Android how installing goes. If it works, Android ends this app and starts the new one. */
    class Answer : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
            if (status == PackageInstaller.STATUS_SUCCESS) return
            if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                if (intent.getBooleanExtra(IS_USER_THERE, false)) {
                    val question = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java) ?: return
                    runCatching { context.startActivity(question.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                } else {
                    // it stays ready, and the first page of the settings offers it
                    val id = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, 0)
                    runCatching { context.packageManager.packageInstaller.abandonSession(id) }
                }
                return
            }
            Log.e(LOG, "the update was not installed: ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}")
            // the user may just have said no
            if (status != PackageInstaller.STATUS_FAILURE_ABORTED) of(context).show(UpdateState.Failed)
        }
    }

    companion object {
        private const val LOG = "Flickwort"
        private const val IS_USER_THERE = "is_user_there"

        /** From Android 12 on, an app can update itself without a question, once the user has allowed it to install apps. */
        val CAN_INSTALL_ALONE = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

        @SuppressLint("StaticFieldLeak") // it is the application's context
        private var updater: Updater? = null

        @Synchronized
        fun of(context: Context) = updater ?: Updater(context.applicationContext).also { updater = it }
    }
}
