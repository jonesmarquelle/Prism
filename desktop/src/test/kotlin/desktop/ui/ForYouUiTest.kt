package desktop.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.prism.music.data.foryou.Discover
import com.prism.music.data.foryou.Mix
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Shelf
import com.prism.music.data.model.Song
import com.prism.music.data.model.SongItem
import desktop.data.MusicSource
import desktop.data.EmptyMusicSource
import desktop.foryou.ForYouHome
import desktop.ui.debug.FakePlayer
import desktop.ui.state.SearchSections
import desktop.ui.state.SearchSource
import desktop.ui.theme.PrismDesktopTheme
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

private class FakeForYou(
    mixes: List<Mix>,
    discovered: Map<String, Mix> = emptyMap(),
    override val discoverOnHome: Boolean = false,
) : ForYouHome {
    override val mixes = MutableStateFlow<List<Mix>?>(mixes)
    override val discovered = MutableStateFlow(discovered)
    var shown = 0
    override fun onHomeShown() { shown++ }
    override suspend fun mix(id: String): Mix? = (mixes.value.orEmpty() + discovered.value.values).firstOrNull { it.id == id }
}

/** Made for you on Home: shown when there are mixes, gone when there are none; a mix opens its page and plays. */
class ForYouUiTest {
    @get:Rule val rule = createComposeRule()

    private val search = SearchSource { SearchSections() }
    private val songs = (1..3).map { Song("s$it", "Made-up song $it", listOf(ArtistRef("Made-up Band", "UCb")), durationSec = 200) }
    private val daily = Mix("daily:1", "Daily Mix 1", "Made-up Band", listOf("Made-up Band"), 0xFFE0533D.toInt(), 0, songs)
    private val time = Mix("time", "Your Monday evening mix", "Made-up Band", listOf("Made-up Band"), 0xFFE76F51.toInt(), 0, songs.reversed())
    private val ytHome = object : MusicSource by EmptyMusicSource {
        override suspend fun home(forceRefresh: Boolean) = listOf(Shelf("Quick picks", items = listOf(SongItem(songs[0]))))
    }

    @Test
    fun homeShowsMadeForYouWhenThereAreMixes() {
        val forYou = FakeForYou(listOf(time, daily))
        val player = FakePlayer()
        rule.setContent { PrismDesktopTheme { PrismDesktopShell(player = player, searchSource = search, musicSource = ytHome, forYou = forYou) } }
        rule.waitForIdle()

        // Replay's card sits above them on a fresh Home: scrolled to first.
        rule.onNodeWithTag("home_made_for_you").performScrollTo().assertIsDisplayed()
        rule.onNodeWithTag("home_made_for_you_item_time").performScrollTo().assertIsDisplayed()
        rule.onNodeWithTag("home_made_for_you_item_daily:1").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("Quick picks").performScrollTo().assertIsDisplayed()
        assertEquals("Home asked for the mixes to be brought up to date", 1, forYou.shown)

        // A click opens the mix's page; Play starts its songs as the queue.
        rule.onNodeWithTag("home_made_for_you_item_daily:1").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("mix_title").assertIsDisplayed()
        rule.onNodeWithTag("mix_track_s2").assertIsDisplayed()
        rule.onNodeWithTag("mix_play").performClick()
        rule.waitForIdle()
        assertEquals(songs to 0, player.playQueueCalls.last())
    }

    @Test
    fun homeHidesMadeForYouWhenThereAreNone() {
        rule.setContent { PrismDesktopTheme { PrismDesktopShell(player = FakePlayer(), searchSource = search, musicSource = ytHome, forYou = FakeForYou(emptyList())) } }
        rule.waitForIdle()
        rule.onNodeWithText("Quick picks").assertIsDisplayed()
        rule.onNodeWithTag("home_made_for_you").assertDoesNotExist()
        rule.onNodeWithTag("home_error").assertDoesNotExist()
    }

    @Test
    fun mixesShowEvenWhenYouTubesHomeIsEmpty() {
        rule.setContent { PrismDesktopTheme { PrismDesktopShell(player = FakePlayer(), searchSource = search, musicSource = EmptyMusicSource, forYou = FakeForYou(listOf(daily))) } }
        rule.waitForIdle()
        rule.onNodeWithTag("home_made_for_you").assertIsDisplayed()
        rule.onNodeWithTag("home_empty").assertDoesNotExist()
    }

    @Test
    fun newToYouShowsOnlyWhenItIsOnHome() {
        val newMix = daily.copy(id = Discover.NEW, title = "New to you")
        rule.setContent {
            PrismDesktopTheme {
                PrismDesktopShell(player = FakePlayer(), searchSource = search, musicSource = ytHome, forYou = FakeForYou(listOf(daily), mapOf(Discover.NEW to newMix), discoverOnHome = true))
            }
        }
        rule.waitForIdle()
        rule.onNodeWithTag("home_new_to_you").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun startRadioIsOfferedForTheSongPlaying() {
        val player = FakePlayer().apply { playQueue(songs, 1) }
        var radioFor: Song? = null
        rule.setContent {
            PrismDesktopTheme {
                PrismDesktopShell(player = player, searchSource = search, initialFullPlayerOpen = true, onStartRadio = { radioFor = it })
            }
        }
        rule.waitForIdle()
        rule.onNodeWithTag("start_radio").performClick()
        rule.waitForIdle()
        assertEquals(songs[1], radioFor)
    }
}
