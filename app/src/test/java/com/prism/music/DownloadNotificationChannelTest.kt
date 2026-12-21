package com.prism.music

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.prism.music.download.DOWNLOAD_CHANNEL
import com.prism.music.download.ensureDownloadChannel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * I109 (1.8.9): the download notification channel must use IMPORTANCE_MIN and silent presentation so the Now Playing
 * media notification stays prominent while songs are downloading.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class DownloadNotificationChannelTest {
    @Test fun downloadChannelIsMinImportanceSilentAndReplacesLegacyChannel() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("downloads", "Downloads", NotificationManager.IMPORTANCE_LOW))

        ensureDownloadChannel(context)

        assertNull("legacy IMPORTANCE_LOW channel should be removed", nm.getNotificationChannel("downloads"))
        val channel = nm.getNotificationChannel(DOWNLOAD_CHANNEL)
        assertNotNull("quiet download channel must exist", channel)
        assertEquals(NotificationManager.IMPORTANCE_MIN, channel!!.importance)
        assertNull("download channel must be silent", channel.sound)
        assertFalse("download channel must not vibrate", channel.shouldVibrate())
        assertFalse("download channel must not show badge", channel.canShowBadge())
    }
}
