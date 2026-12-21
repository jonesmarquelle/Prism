package desktop.ui.podcasts

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import desktop.podcasts.DesktopPodcasts
import desktop.podcasts.PodcastSource
import desktop.ui.state.Route
import desktop.ui.theme.PrismDesktopTheme
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PodcastsUiTest {
    @get:Rule val rule = createComposeRule()
    @get:Rule val tmp = TemporaryFolder()

    private val feedXml = """
        <?xml version="1.0" encoding="UTF-8"?>
        <rss version="2.0" xmlns:itunes="http://www.itunes.com/dtds/podcast-1.0.dtd">
          <channel>
            <title>Made-Up Dispatch</title>
            <description>Weekly fictional notes.</description>
            <itunes:author>Sam Fictional</itunes:author>
            <item>
              <guid>ep-alpha</guid>
              <title>Harbor Lights</title>
              <description>Foghorns in an imaginary bay.</description>
              <enclosure url="https://example.invalid/alpha.mp3" type="audio/mpeg" length="1000" />
              <itunes:duration>15:00</itunes:duration>
            </item>
            <item>
              <guid>ep-beta</guid>
              <title>Mountain Trains</title>
              <description>Steam whistles in the fictional Alps.</description>
              <enclosure url="https://example.invalid/beta.mp3" type="audio/mpeg" length="1000" />
              <itunes:duration>20:00</itunes:duration>
            </item>
          </channel>
        </rss>
    """.trimIndent()

    private fun fakeFeedClient(): OkHttpClient = OkHttpClient.Builder()
        .addInterceptor { chain ->
            Response.Builder()
                .request(Request.Builder().url(chain.request().url).build())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(feedXml.toResponseBody("application/rss+xml".toMediaType()))
                .build()
        }
        .build()

    @Test
    fun podcastsScreenShowsContinueListeningRssAndCyclesSpeed() {
        val podcasts = DesktopPodcasts(tmp.root, PodcastSource.None, feedClient = fakeFeedClient())
        val show = runBlocking { podcasts.rss.add("https://example.invalid/dispatch.xml") }
        val inProgressEp = Song("ep-inprog", "Unfinished Episode", listOf(ArtistRef("Host")), durationSec = 600, isEpisode = true)
        podcasts.progress.save(inProgressEp, 120_000L, 600_000L)

        var navigated: Route? = null
        var played: Song? = null

        rule.setContent {
            PrismDesktopTheme {
                PodcastsScreen(
                    podcasts = podcasts,
                    signedIn = false,
                    currentSongId = null,
                    onPlayEpisode = { played = it },
                    onNavigate = { navigated = it },
                )
            }
        }

        rule.waitForIdle()
        rule.onNodeWithTag("screen_podcasts").assertIsDisplayed()
        rule.onNodeWithTag("podcasts_continue").assertIsDisplayed()
        rule.onNodeWithText("Unfinished Episode").assertIsDisplayed()
        rule.onNodeWithTag("podcast_rss_show_${show.id}").assertIsDisplayed()

        // Speed button cycles 1× -> 1.25×.
        rule.onNodeWithTag("podcasts_speed").assertTextEquals("1×")
        rule.onNodeWithTag("podcasts_speed").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("podcasts_speed").assertTextEquals("1.25×")
        assertEquals(1.25f, podcasts.speed.value)

        // Clicking continue listening plays the episode; clicking the RSS show navigates to it.
        rule.onNodeWithTag("podcast_continue_${inProgressEp.id}").performClick()
        assertEquals(inProgressEp.id, played?.id)

        rule.onNodeWithTag("podcast_rss_show_${show.id}").performClick()
        assertEquals(Route.Podcast(show.id, show.title), navigated)
    }

    @Test
    fun addRssDialogAddsShowAndNavigates() {
        val podcasts = DesktopPodcasts(tmp.root, PodcastSource.None, feedClient = fakeFeedClient())
        var navigated: Route? = null

        rule.setContent {
            PrismDesktopTheme {
                PodcastsScreen(
                    podcasts = podcasts,
                    signedIn = false,
                    currentSongId = null,
                    onPlayEpisode = {},
                    onNavigate = { navigated = it },
                )
            }
        }

        rule.onNodeWithTag("podcasts_add_rss").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("dialog_add_rss").assertIsDisplayed()
        rule.onNodeWithTag("rss_address_input").performTextInput("https://example.invalid/dispatch.xml")
        rule.onNodeWithTag("rss_add_confirm").performClick()

        rule.waitUntil(5_000) { navigated is Route.Podcast }
        assertEquals(1, podcasts.rss.shows.value.size)
        assertEquals("Made-Up Dispatch", (navigated as Route.Podcast).title)
    }

    @Test
    fun podcastShowScreenSearchesEpisodesAndPlays() {
        val podcasts = DesktopPodcasts(tmp.root, PodcastSource.None, feedClient = fakeFeedClient())
        val show = runBlocking { podcasts.rss.add("https://example.invalid/dispatch.xml") }
        var played: Song? = null

        rule.setContent {
            PrismDesktopTheme {
                PodcastShowScreen(
                    showId = show.id,
                    initialTitle = show.title,
                    podcasts = podcasts,
                    currentSongId = null,
                    onPlayEpisode = { played = it },
                    onNavigate = {},
                    onBack = {},
                )
            }
        }

        rule.waitForIdle()
        rule.onNodeWithTag("screen_podcast_show").assertIsDisplayed()
        rule.onNodeWithText("Harbor Lights").assertIsDisplayed()
        rule.onNodeWithText("Mountain Trains").assertIsDisplayed()

        // Search filters episodes by title/description.
        rule.onNodeWithTag("podcast_episode_search").performTextInput("Alps")
        rule.waitForIdle()
        rule.onNodeWithText("Mountain Trains").assertIsDisplayed()
        rule.onNodeWithText("Harbor Lights").assertDoesNotExist()

        rule.onNodeWithText("Mountain Trains").performClick()
        assertTrue(played?.title == "Mountain Trains")
    }
}
