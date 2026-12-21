package com.prism.music.data

import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.prism.music.OwnWorkManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The hourly account read: scheduled signed in and off a TV, cancelled on sign-out, hourly with network + battery rules. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class AccountPullWorkerTest {
    @get:Rule val workManager = OwnWorkManager()

    private val context get() = RuntimeEnvironment.getApplication()
    private val jobs get() = AccountPullWorker.AppJobs(context)

    private fun infos(): List<WorkInfo> =
        WorkManager.getInstance(context).getWorkInfosForUniqueWork(AccountPullWorker.workName()).get()
            .filter { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.RUNNING }

    @Test fun scheduledWhenSignedInOffATv() {
        AccountPullWorker.keepScheduled(signedIn = true, isTv = false, jobs = jobs)
        val i = infos().single()
        assertTrue(i.constraints.requiredNetworkType == androidx.work.NetworkType.UNMETERED)
        assertTrue(i.constraints.requiresBatteryNotLow())
        assertEquals(60 * 60_000L, i.periodicityInfo?.repeatIntervalMillis)
    }

    /** A test build before this one scheduled it for any network: the same job gets the new rule, not only a new install. */
    @Test fun anOlderJobGetsTheWifiRule() {
        val old = androidx.work.PeriodicWorkRequestBuilder<AccountPullWorker>(1, java.util.concurrent.TimeUnit.HOURS)
            .setConstraints(androidx.work.Constraints.Builder().setRequiredNetworkType(androidx.work.NetworkType.CONNECTED).build()).build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(AccountPullWorker.workName(), androidx.work.ExistingPeriodicWorkPolicy.KEEP, old).result.get()
        AccountPullWorker.keepScheduled(signedIn = true, isTv = false, jobs = jobs)
        assertEquals(androidx.work.NetworkType.UNMETERED, infos().single().constraints.requiredNetworkType)
    }

    @Test fun notScheduledOnATv() {
        AccountPullWorker.keepScheduled(signedIn = true, isTv = true, jobs = jobs)
        assertTrue(infos().isEmpty())
    }

    @Test fun notScheduledSignedOut() {
        AccountPullWorker.keepScheduled(signedIn = false, isTv = false, jobs = jobs)
        assertTrue(infos().isEmpty())
    }

    @Test fun cancelledOnSignOut() {
        AccountPullWorker.keepScheduled(signedIn = true, isTv = false, jobs = jobs)
        assertEquals(1, infos().size)
        AccountPullWorker.keepScheduled(signedIn = false, isTv = false, jobs = jobs)
        assertTrue(infos().isEmpty())
    }

    @Test fun signingInTwiceKeepsOneJob() {
        repeat(2) { AccountPullWorker.keepScheduled(signedIn = true, isTv = false, jobs = jobs) }
        assertEquals(1, infos().size)
    }
}
