package com.prism.music

import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import android.net.Uri
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadProgress
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.offline.DownloadService
import androidx.media3.session.DefaultMediaNotificationProvider
import com.prism.music.data.innertube.InnerTube
import com.prism.music.data.model.Song
import com.prism.music.download.PrismDownloadService
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config

/**
 * I157 (1.8.9): "Downloading a song / Getting ready…" stayed up with nothing downloading. The download service used the
 * media notification's id, so what it last posted lived on under the playback service; and it said a song was coming
 * down when there were only removals, a music video's parts, or nothing.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = PrismApp::class)
class DownloadNotificationHonestyTest {
    private val app get() = RuntimeEnvironment.getApplication() as PrismApp
    private lateinit var controller: ServiceController<PrismDownloadService>
    private val service get() = controller.get()

    @Before fun start() {
        DownloadService.clearDownloadManagerHelpers()
        app.container.visible.value = true
        controller = Robolectric.buildService(PrismDownloadService::class.java).create()
    }

    @After fun stop() {
        controller.destroy()
        DownloadService.clearDownloadManagerHelpers()
        app.container.visible.value = false
    }

    private fun song(id: String, title: String) = InnerTube.json.encodeToString(Song.serializer(), Song(id = id, title = title))

    private fun download(id: String, data: String, state: Int, percent: Float = -1f): Download {
        val request = DownloadRequest.Builder(id, Uri.parse("prism://audio/$id")).setData(data.toByteArray()).build()
        val progress = DownloadProgress().apply { percentDownloaded = percent }
        return Download(request, state, 0, 0, -1, 0, Download.FAILURE_REASON_NONE, progress)
    }

    /** A video's picture or sound: what [com.prism.music.download.DownloadRepository.downloadVideo] puts in it. */
    private fun part(prefix: String, songId: String, title: String, state: Int, percent: Float) =
        download(prefix + songId, """{"song":${song(songId, title)},"videoId":"vid$songId"}""", state, percent)

    private fun notification(vararg downloads: Download): Notification {
        val m = PrismDownloadService::class.java.getDeclaredMethod("getForegroundNotification", MutableList::class.java, Int::class.javaPrimitiveType)
        m.isAccessible = true
        return m.invoke(service, downloads.toMutableList(), 0) as Notification
    }

    private val Notification.title get() = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()
    private val Notification.text get() = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
    private val Notification.percent get() = extras.getInt(Notification.EXTRA_PROGRESS)
    private val Notification.unknownProgress get() = extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE)
    private val Notification.buttons get() = actions.orEmpty().map { it.title.toString() }

    /** The real path: the id the service goes to the foreground with. Media3's media notification holds 1001. */
    @Test fun theDownloadsNotificationHasItsOwnId() {
        val intent = Intent(app, PrismDownloadService::class.java)
            .setAction(DownloadService.ACTION_INIT).putExtra(DownloadService.KEY_FOREGROUND, true)
        service.onStartCommand(intent, 0, 1)
        val id = Shadows.shadowOf(service).lastForegroundNotificationId
        assertNotEquals("the service put up no notification", 0, id)
        assertNotEquals(DefaultMediaNotificationProvider.DEFAULT_NOTIFICATION_ID, id)
    }

    /** What's left on screen when it stops doesn't take the media notification's place. */
    @Test fun theMediaNotificationIsLeftAlone() {
        val manager = app.getSystemService(NotificationManager::class.java)
        val media = Notification.Builder(app, "media").setContentTitle("Playing").setSmallIcon(R.drawable.ic_notification).build()
        manager.notify(DefaultMediaNotificationProvider.DEFAULT_NOTIFICATION_ID, media)
        val intent = Intent(app, PrismDownloadService::class.java)
            .setAction(DownloadService.ACTION_INIT).putExtra(DownloadService.KEY_FOREGROUND, true)
        service.onStartCommand(intent, 0, 1)
        val shadow = Shadows.shadowOf(manager)
        assertEquals("Playing", shadow.getNotification(DefaultMediaNotificationProvider.DEFAULT_NOTIFICATION_ID)?.title)
    }

    @Test fun nothingLeftDoesNotClaimADownload() {
        val n = notification()
        assertEquals("Downloads", n.title)
        assertNull(n.text)
        assertFalse(n.unknownProgress)
        assertEquals(emptyList<String>(), n.buttons)
    }

    @Test fun removalsSayRemoving() {
        val one = notification(download("a", song("a", "Alpha"), Download.STATE_REMOVING))
        assertEquals("Removing a download", one.title)
        assertNull(one.text)
        assertEquals(emptyList<String>(), one.buttons)
        // A song and its video's two parts are one download.
        val two = notification(
            download("a", song("a", "Alpha"), Download.STATE_REMOVING),
            part("vpic:", "a", "Alpha", Download.STATE_REMOVING, -1f),
            part("vaud:", "a", "Alpha", Download.STATE_REMOVING, -1f),
            download("b", song("b", "Beta"), Download.STATE_REMOVING),
        )
        assertEquals("Removing 2 downloads", two.title)
    }

    @Test fun aVideosPartsCountAsItsSong() {
        val n = notification(
            part("vpic:", "a", "Alpha", Download.STATE_DOWNLOADING, 20f),
            part("vaud:", "a", "Alpha", Download.STATE_DOWNLOADING, 60f),
        )
        assertEquals("Downloading a song", n.title)
        assertEquals("Alpha", n.text)
        assertEquals(40, n.percent)
        assertEquals(listOf("Cancel"), n.buttons)
    }

    @Test fun aSongAndItsVideoAreOneSongAmongTwo() {
        val n = notification(
            download("a", song("a", "Alpha"), Download.STATE_DOWNLOADING, 90f),
            part("vpic:", "a", "Alpha", Download.STATE_QUEUED, 10f),
            download("b", song("b", "Beta"), Download.STATE_QUEUED, 0f),
            download("c", song("c", "Gone"), Download.STATE_REMOVING),
        )
        assertEquals("Downloading 2 songs", n.title)
        assertEquals("Alpha", n.text)
        assertEquals(25, n.percent) // Alpha (90 + 10) / 2 = 50, Beta 0.
        assertEquals(listOf("Cancel"), n.buttons)
    }

    /** As before: songs coming down keep their count, title, percent and Cancel. */
    @Test fun songsComingDownReadAsBefore() {
        val n = notification(
            download("a", song("a", "Alpha"), Download.STATE_QUEUED, 0f),
            download("b", song("b", "Beta"), Download.STATE_DOWNLOADING, 50f),
        )
        assertEquals("Downloading 2 songs", n.title)
        assertEquals("Beta", n.text)
        assertEquals(25, n.percent)
        assertEquals(listOf("Cancel"), n.buttons)
    }
}
