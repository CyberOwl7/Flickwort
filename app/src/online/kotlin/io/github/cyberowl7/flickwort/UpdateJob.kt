// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.util.Log
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** What Android lets the online edition do on its own, always without mobile data. */
class UpdateJob : JobService() {
    @Volatile
    private var isStopped = false

    override fun onStartJob(params: JobParameters): Boolean {
        when (params.jobId) {
            UPDATE -> Updater.of(this).updateAlone({ !isStopped }) { jobFinished(params, false) }
            LANGUAGES -> thread { jobFinished(params, !LanguageStore.of(this).fetchMissing()) }
        }
        return true
    }

    /** The network is gone or someone uses the phone. A download may still end, but nothing is installed then. */
    override fun onStopJob(params: JobParameters): Boolean {
        if (params.jobId == UPDATE) isStopped = true
        return params.jobId == LANGUAGES
    }

    companion object {
        private const val UPDATE = 1
        private const val LANGUAGES = 2

        /**
         * Plans a daily look for updates if the user wants that, and a download of the languages that are turned on but
         * missing. Called at every start, because Android forgets the plan when the phone restarts.
         */
        fun schedule(context: Context) {
            val jobs = context.getSystemService(JobScheduler::class.java)
            val preferences = Preferences(context)
            val wantsUpdates = Edition.CAN_UPDATE && preferences.updatesItself
            try {
                if (Edition.CAN_UPDATE) Updater.of(context) // cleans up after an update
                if (!wantsUpdates) jobs.cancel(UPDATE)
                else if (jobs.getPendingJob(UPDATE) == null) {
                    // an update ends the keyboard for a moment, so nobody should be typing
                    jobs.schedule(job(context, UPDATE).setPeriodic(TimeUnit.DAYS.toMillis(1)).setRequiresDeviceIdle(true).build())
                }
                val isMissing = preferences.languages.any { !Edition.has(context, it) }
                if (isMissing && jobs.getPendingJob(LANGUAGES) == null) jobs.schedule(job(context, LANGUAGES).build())
            } catch (error: RuntimeException) {
                Log.e("Flickwort", "can't plan updates", error) // typing works without them
            }
        }

        private fun job(context: Context, id: Int) =
            JobInfo.Builder(id, ComponentName(context, UpdateJob::class.java)).setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED)
    }
}
