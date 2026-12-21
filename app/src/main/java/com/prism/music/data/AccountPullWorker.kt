package com.prism.music.data

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.prism.music.container
import java.util.concurrent.TimeUnit

/**
 * plan-sync 1a: once an hour, on an unmetered network, battery not low, the same read of the account's likes and playlists as at
 * start ([LibraryRepository.sync]), so the library is current when Prism opens. Only while signed in and never on a TV;
 * signing out cancels it ([keepScheduled]). Wi-Fi only, the owner's choice (16 Dec 2026): a read is 0.6 to 0.8 MB at 1,000
 * likes, every hour. Opening Prism reads on any network.
 */
class AccountPullWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val c = applicationContext.container
        if (!c.settings.current.isLoggedIn || c.isTv) { cancel(applicationContext); return Result.success() }
        c.library.sync()
        return Result.success()
    }

    interface Jobs {
        fun schedule()
        fun cancel()
    }

    /** The app's [Jobs]. */
    class AppJobs(private val context: Context) : Jobs {
        override fun schedule() = schedule(context)
        override fun cancel() = cancel(context)
    }

    companion object {
        private const val NAME = "account_pull"
        const val HOURS = 1L

        fun schedule(context: Context) {
            val constraints = Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).setRequiresBatteryNotLow(true).build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                NAME, ExistingPeriodicWorkPolicy.UPDATE,
                PeriodicWorkRequestBuilder<AccountPullWorker>(HOURS, TimeUnit.HOURS).setConstraints(constraints).build(),
            )
        }

        fun cancel(context: Context) { WorkManager.getInstance(context).cancelUniqueWork(NAME) }

        /** Scheduled only signed in and off a TV; signing out (or a TV) cancels it. */
        fun keepScheduled(signedIn: Boolean, isTv: Boolean, jobs: Jobs) { if (signedIn && !isTv) jobs.schedule() else jobs.cancel() }

        fun workName() = NAME
    }
}
