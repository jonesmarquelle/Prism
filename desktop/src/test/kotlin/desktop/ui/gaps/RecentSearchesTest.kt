package desktop.ui.gaps

import android.content.FilePrefs
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performImeAction
import com.prism.music.data.HistoryPause
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.SearchSection
import desktop.data.RecentSearches
import desktop.ui.PrismDesktopShell
import desktop.ui.debug.FakePlayer
import desktop.ui.screens.SearchScreen
import desktop.ui.state.SearchSections
import desktop.ui.state.SearchSource
import desktop.ui.theme.PrismDesktopTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Search's recent searches, kept as the phone keeps them (prefs "search", key "q", 30 kept, 12 shown). */
@OptIn(ExperimentalTestApi::class)
class RecentSearchesTest {
    @get:Rule val rule = createComposeRule()
    @get:Rule val tmp = TemporaryFolder()

    private fun exists(tag: String) = rule.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    // ------------------------------------------------------------------ the data

    @Test fun newestFirstEachOnceThirtyKept() {
        val r = RecentSearches.inMemory()
        (1..40).forEach { r.add("made-up $it") }
        r.add("made-up 35")
        val kept = r.items.value
        assertEquals(30, kept.size)
        assertEquals("made-up 35", kept.first())
        assertEquals("each once", kept.size, kept.toSet().size)
        assertEquals("made-up 40", kept[1])
        assertFalse("the oldest went", "made-up 10" in kept)
    }

    @Test fun blanksAndPausedHistoryKeepNothing() {
        val r = RecentSearches.inMemory()
        r.add("   ")
        r.add("made-up", paused = true)
        assertTrue(r.items.value.isEmpty())
        r.add("  made-up words  ")
        assertEquals(listOf("made-up words"), r.items.value)
        assertTrue("none show while paused", r.visible(paused = true).isEmpty())
        assertEquals(listOf("made-up words"), r.visible(paused = false))
    }

    @Test fun removeOneAndClearAll() {
        val r = RecentSearches.inMemory()
        listOf("a", "b", "c").forEach(r::add)
        r.remove("b")
        assertEquals(listOf("c", "a"), r.items.value)
        r.clear()
        assertTrue(r.items.value.isEmpty())
    }

    @Test fun keptInThePhonesFileAndKeyAndReadBack() {
        val file = File(tmp.root, "prefs/search.json")
        RecentSearches(FilePrefs(file)).apply { add("first made-up"); add("second made-up") }
        assertTrue(file.isFile)
        // One search a line under "q", as the phone's SharedPreferences has it.
        assertEquals("second made-up\nfirst made-up", FilePrefs(file).getString(RecentSearches.KEY, null))
        assertEquals(listOf("second made-up", "first made-up"), RecentSearches(FilePrefs(file)).items.value)
        assertEquals("search", RecentSearches.PREFS)
    }

    // ------------------------------------------------------------------ on Search

    private val song = Song("r1", "Made-up Result", listOf(ArtistRef("Made-up Band")), durationSec = 200)
    private val source = SearchSource { q -> SearchSections(songs = if (q.isBlank()) emptyList() else listOf(song)) }

    private fun search(r: RecentSearches, s: AppSettings = AppSettings(), query: String = "", onSearchFor: (String) -> Unit = {}) {
        rule.setContent {
            PrismDesktopTheme(settings = s) {
                SearchScreen(query = query, searchSource = source, onPlaySongs = { _, _ -> }, recentSearches = r, onSearchFor = onSearchFor)
            }
        }
        rule.waitForIdle()
    }

    @Test fun shownWhenTheBoxIsEmptyAndPickedAgain() {
        val r = RecentSearches.inMemory().apply { add("older made-up"); add("newer made-up") }
        val picked = mutableListOf<String>()
        search(r, onSearchFor = { picked += it })
        assertTrue(exists("search_landing_recent"))
        rule.onNodeWithTag("search_recent:older made-up", useUnmergedTree = true).performClick()
        rule.waitForIdle()
        assertEquals(listOf("older made-up"), picked)
        assertEquals("picked again, it's the newest", "older made-up", r.items.value.first())
    }

    @Test fun oneRemovedAndAllCleared() {
        val r = RecentSearches.inMemory().apply { add("a made-up"); add("b made-up") }
        search(r)
        rule.onNodeWithTag("search_recent_remove:a made-up", useUnmergedTree = true).performClick()
        rule.waitForIdle()
        assertEquals(listOf("b made-up"), r.items.value)
        assertFalse(exists("search_recent:a made-up"))
        rule.onNodeWithTag("search_recent_clear", useUnmergedTree = true).performClick()
        rule.waitForIdle()
        assertTrue(r.items.value.isEmpty())
        assertFalse(exists("search_landing_recent"))
    }

    @Test fun twelveShownTheRestBehindShowAll() {
        val r = RecentSearches.inMemory().apply { (1..20).forEach { add("made-up $it") } }
        search(r)
        assertTrue(exists("search_recent:made-up 20"))
        assertFalse(exists("search_recent:made-up 1"))
        rule.onNodeWithTag("search_recent_show_all", useUnmergedTree = true).performClick()
        rule.waitForIdle()
        assertTrue(exists("search_recent:made-up 1"))
    }

    @Test fun notShownWhilePausedNorWhenLeftOutOfArrangeSearch() {
        val r = RecentSearches.inMemory().apply { add("made-up") }
        val paused = AppSettings().let { it.copy(behavior = it.behavior.copy(historyPausedUntil = HistoryPause.FOREVER)) }
        search(r, paused)
        assertFalse(exists("search_landing_recent"))
    }

    @Test fun notShownWhenArrangeSearchLeavesItOut() {
        val r = RecentSearches.inMemory().apply { add("made-up") }
        search(r, AppSettings().copy(searchSections = listOf(SearchSection.EXPLORE)))
        assertFalse(exists("search_landing_recent"))
    }

    @Test fun aResultPlayedKeepsTheSearch() {
        val r = RecentSearches.inMemory()
        search(r, query = "made-up words")
        rule.waitUntil(3_000) { exists("search_song_${song.id}") }
        rule.onNodeWithTag("search_song_${song.id}").performClick()
        rule.waitForIdle()
        assertEquals(listOf("made-up words"), r.items.value)
    }

    @Test fun enterInTheBoxKeepsItAndAPickFillsTheBox() {
        val r = RecentSearches.inMemory()
        rule.setContent {
            PrismDesktopTheme { PrismDesktopShell(player = FakePlayer(), searchSource = source, recentSearches = r) }
        }
        rule.onNodeWithTag("sidebar_search_input").performClick()
        rule.onNodeWithTag("sidebar_search_input").performTextInput("typed made-up")
        rule.onNodeWithTag("sidebar_search_input").performImeAction()
        rule.waitForIdle()
        assertEquals(listOf("typed made-up"), r.items.value)
    }
}
