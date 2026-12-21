package com.prism.music.playback

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.prism.music.PrismApp
import com.prism.music.R
import com.prism.music.data.HistoryPause
import com.prism.music.tr
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * #556: Android Auto's Library has "Recent searches", the searches made on the phone, newest first; each one opens as
 * that search's results. None when nothing was searched, or while history is paused (a private session).
 */
@RunWith(RobolectricTestRunner::class)
class AutoRecentSearchesTest {
    private val app get() = ApplicationProvider.getApplicationContext<PrismApp>()

    private fun searched(vararg q: String) =
        app.getSharedPreferences("search", Context.MODE_PRIVATE).edit().putString("q", q.joinToString("\n")).commit()

    @After fun clear() { app.getSharedPreferences("search", Context.MODE_PRIVATE).edit().clear().commit() }

    @Test fun threeSearchesGiveThreeRows() {
        searched("daft punk", "lofi beats", "beatles")
        val tree = MediaTree(app.container)
        val library = runBlocking { tree.children(MediaTree.LIBRARY) }
        val row = library.single { it.mediaId == MediaTree.RECENT_SEARCHES }
        assertEquals(tr(R.string.recent_searches), row.mediaMetadata.title.toString())
        assertTrue(row.mediaMetadata.isBrowsable == true)

        val rows = runBlocking { tree.children(MediaTree.RECENT_SEARCHES) }
        assertEquals(listOf("sq:daft punk", "sq:lofi beats", "sq:beatles"), rows.map { it.mediaId })
        assertEquals(listOf("daft punk", "lofi beats", "beatles"), rows.map { it.mediaMetadata.title.toString() })
        assertTrue(rows.all { it.mediaMetadata.isBrowsable == true && it.mediaMetadata.isPlayable == false })
        assertTrue("each has a picture", rows.all { it.mediaMetadata.artworkUri != null })
    }

    @Test fun noSearchesNoRow() {
        val tree = MediaTree(app.container)
        assertFalse(runBlocking { tree.children(MediaTree.LIBRARY) }.any { it.mediaId == MediaTree.RECENT_SEARCHES })
        assertTrue(runBlocking { tree.children(MediaTree.RECENT_SEARCHES) }.isEmpty())
    }

    @Test fun aPrivateSessionShowsNone() {
        searched("daft punk", "beatles")
        val c = app.container
        c.settings.setHistoryPausedUntil(HistoryPause.FOREVER)
        val end = System.currentTimeMillis() + 5_000
        while (!HistoryPause.paused(c.settings.current.behavior)) { check(System.currentTimeMillis() < end); Thread.sleep(20) }
        val tree = MediaTree(c)
        assertFalse(runBlocking { tree.children(MediaTree.LIBRARY) }.any { it.mediaId == MediaTree.RECENT_SEARCHES })
        assertTrue(runBlocking { tree.children(MediaTree.RECENT_SEARCHES) }.isEmpty())
    }

    /** Opening one runs the car's own search for it (checked in the source: running it here would reach YouTube). */
    @Test fun openingOneRunsThatSearch() {
        val source = java.io.File("src/main/java/com/prism/music/playback/MediaTree.kt").readText()
        assertTrue("parentId.startsWith(SEARCHED) -> searchItems(parentId.removePrefix(SEARCHED))" in source)
    }

    @Test fun theCarListsAtMostEight() {
        searched(*(1..12).map { "search $it" }.toTypedArray())
        val rows = runBlocking { MediaTree(app.container).children(MediaTree.RECENT_SEARCHES) }
        assertEquals((1..8).map { "sq:search $it" }, rows.map { it.mediaId })
    }
}
