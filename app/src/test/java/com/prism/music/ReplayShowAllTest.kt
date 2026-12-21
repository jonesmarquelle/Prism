package com.prism.music

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.dp
import androidx.navigation.compose.rememberNavController
import com.prism.music.data.db.PlayEventEntity
import com.prism.music.data.db.SongEntity
import com.prism.music.data.prefs.AppSettings
import com.prism.music.ui.LocalNavigator
import com.prism.music.ui.Navigator
import com.prism.music.ui.screens.ReplayContent
import com.prism.music.ui.screens.ReplaySections
import com.prism.music.ui.screens.ReplayTags
import com.prism.music.ui.screens.replayEverySong
import com.prism.music.ui.theme.LocalContainer
import com.prism.music.ui.theme.PrismTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.LocalDateTime
import java.time.ZoneId

/** #495 (1.8.8.5 L13): the recap's song list ends with "Show all", which lists every song of the month, not only 100. */
@RunWith(RobolectricTestRunner::class)
@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h2000dp-xhdpi", application = android.app.Application::class)
class ReplayShowAllTest {
    @get:Rule val compose = createComposeRule()

    private val made = lazy { AppContainer(RuntimeEnvironment.getApplication()) }
    private val c by made
    @org.junit.After fun close() = made.closeAfterTest()

    private val zone = ZoneId.systemDefault()
    private fun at(day: Int, minute: Int) = LocalDateTime.of(2026, 10, day, 12, 0).plusMinutes(minute.toLong()).atZone(zone).toInstant().toEpochMilli()
    private val from = at(1, 0) - 12 * 3_600_000L
    private val to = LocalDateTime.of(2026, 11, 1, 0, 0).atZone(zone).toInstant().toEpochMilli()

    /** 150 songs played in October 2026, song 1 the longest, song 150 the shortest. */
    private fun seed() = runBlocking {
        val songs = (1..150).map { SongEntity("s$it", "Tune $it", "Artist $it", "UCa$it", "Album $it", null, 200, null, primaryArtist = "Artist $it") }
        c.db.songs().upsertAll(songs)
        (1..150).forEach { c.db.plays().insert(PlayEventEntity(songId = "s$it", timestamp = at(1 + it % 28, it), playedMs = 200_000L - it * 1_000L)) }
    }

    @Test fun everySongComesBack() {
        seed()
        val all = runBlocking { replayEverySong(c.imports.replay(), from, to) }
        assertEquals(150, all.size)
        assertEquals("s1", all.first().songId)
        assertEquals("s150", all.last().songId)
    }

    @Test fun showAllOnlyWithMoreThanTheTop100() {
        assertTrue(ReplaySections.hasMoreSongs(100, 150))
        assertFalse(ReplaySections.hasMoreSongs(100, 100))
        assertFalse(ReplaySections.hasMoreSongs(40, 41))
    }

    @Test fun showAllListsTheRest() {
        seed()
        compose.setContent {
            val nav = Navigator(rememberNavController(), openPlayer = {})
            CompositionLocalProvider(LocalContainer provides c, LocalNavigator provides nav) {
                PrismTheme(AppSettings(), artworkColor = null) { ReplayContent(0.dp, startPeriod = "m2026-9") }
            }
        }
        // Nudged as ReplaySectionsTest does: under Robolectric the list can keep its count from before the numbers came.
        compose.waitUntil(20_000) {
            runCatching { compose.onAllNodes(hasScrollToIndexAction(), useUnmergedTree = true)[0].performScrollToIndex(0) }
            compose.onAllNodes(hasTestTag(ReplayTags.HERO_LABEL), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
        // The page's own list (the first; the chips' row comes inside it).
        val page = compose.onAllNodes(hasScrollToNodeAction(), useUnmergedTree = true)[0]
        page.performScrollToNode(hasTestTag(ReplayTags.SHOW_ALL_SONGS))
        // Only the top 100 so far.
        assertTrue(compose.onAllNodes(hasText("Tune 101"), useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
        compose.onNode(hasTestTag(ReplayTags.SHOW_ALL_SONGS), useUnmergedTree = true).performClick()
        compose.waitUntil(10_000) { compose.onAllNodes(hasTestTag(ReplayTags.SHOW_ALL_SONGS), useUnmergedTree = true).fetchSemanticsNodes().isEmpty() }
        page.performScrollToNode(hasText("Tune 150"))
        assertTrue(compose.onAllNodes(hasText("Tune 150"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
    }
}
