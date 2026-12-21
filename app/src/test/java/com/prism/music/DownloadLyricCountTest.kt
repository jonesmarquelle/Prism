package com.prism.music

import androidx.media3.exoplayer.offline.Download
import com.prism.music.data.db.LyricsEntity
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.LyricsSource
import com.prism.music.download.DownloadInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * I122 (#679): at every start Prism read and parsed every downloaded song's saved lyrics again, all in a row, while
 * the listener was scrolling. A song's lyrics are now read once, and again only when they change.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class DownloadLyricCountTest {
    private val made = lazy { AppContainer(RuntimeEnvironment.getApplication()) }
    private val c by made

    @org.junit.After fun close() = made.closeAfterTest()

    private val later = 2_000_000_000_000L
    private val first = Song("lyricsOnce1", "First", emptyList(), durationSec = 200)
    private val second = Song("lyricsOnce2", "Second", emptyList(), durationSec = 200)
    private val third = Song("lyricsOnce3", "Third", emptyList(), durationSec = 200)

    private fun downloaded(vararg songs: Song) {
        // Newest first, the order they're gone through in.
        val map = songs.withIndex().associate { (i, s) -> s.id to DownloadInfo(s, Download.STATE_COMPLETED, 100f, 1L, addedAt = 1_000L - i) }
        for (name in listOf("_media", "_downloads")) {
            val field = c.downloads.javaClass.getDeclaredField(name).apply { isAccessible = true }
            @Suppress("UNCHECKED_CAST")
            (field.get(c.downloads) as MutableStateFlow<Map<String, DownloadInfo>>).value = map
        }
    }

    private fun save(song: Song, content: String, at: Long = later) = runBlocking {
        c.db.lyrics().put(LyricsEntity(song.id, LyricsSource.LRCLIB.name, true, content, at))
    }

    private fun backfillUntil(done: (Map<String, Int>) -> Boolean) {
        c.downloads.backfillLyrics()
        val end = System.currentTimeMillis() + 15_000
        while (!done(c.downloads.lyricLevels.value)) {
            check(System.currentTimeMillis() < end) { "levels: ${c.downloads.lyricLevels.value}" }
            shadowOf(android.os.Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
    }

    @Test fun aSongsSavedLyricsAreReadOnceAndAgainOnlyWhenTheyChange() {
        c.downloads
        Thread.sleep(1_000) // the repository's own start-up read of the (empty) download index
        save(first, "Just words, no times")
        downloaded(first)
        backfillUntil { it[first.id] == 1 }

        // Changed behind the stamp's back (same time of saving): only reading it again would tell.
        save(first, "[00:01.00]Now with times\n[00:03.00]Second line")
        downloaded(first, second)
        // The second song comes after the first, so once it's counted the first has been dealt with.
        backfillUntil { second.id in it }
        assertEquals("not read again", 1, c.downloads.lyricLevels.value[first.id])

        // Saved again, as every real change is: read again.
        save(first, "[00:01.00]Now with times\n[00:03.00]Second line", later + 1)
        downloaded(first, second, third)
        backfillUntil { third.id in it }
        assertEquals("read again after a change", 2, c.downloads.lyricLevels.value[first.id])
    }
}
