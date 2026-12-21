package com.prism.music

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import com.prism.music.data.model.CollectionKind
import com.prism.music.data.model.CollectionPage
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.FullWidthPictures
import com.prism.music.ui.LocalNavigator
import com.prism.music.ui.Navigator
import com.prism.music.ui.screens.CollectionContent
import com.prism.music.ui.screens.CollectionType
import com.prism.music.ui.screens.LiveCollection
import com.prism.music.ui.theme.LocalContainer
import com.prism.music.ui.theme.PrismTheme
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * I81 (1.8.9): on an empty Downloads page, "Nothing here yet" and its body text must sit clearly visible above the
 * mini player and bottom tab bar rather than being pushed behind them by the full-size header.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w384dp-h800dp", application = Application::class)
class EmptyDownloadsLayoutTest {
    @get:Rule val compose = createComposeRule()

    private val made = lazy { AppContainer(RuntimeEnvironment.getApplication()) }
    private val c by made

    @After
    fun close() {
        made.closeAfterTest()
    }

    /** Typical bottom chrome height: nav inset + tab bar + mini player. */
    private val bottomChrome = 168.dp

    private fun settings(pictures: FullWidthPictures) = AppSettings().let {
        it.copy(
            playlistHeroCover = pictures != FullWidthPictures.OFF,
            view = it.view.copy(albumHeroCover = pictures == FullWidthPictures.ALBUMS_AND_PLAYLISTS),
        )
    }

    private fun showEmptyDownloads(pictures: FullWidthPictures) {
        val page = CollectionPage(
            "downloads", CollectionKind.PLAYLIST, "Downloads", "Available offline",
            thumbnail = null, songs = emptyList(),
        )
        val live = LiveCollection(page, c.scope, null)
        compose.setContent {
            val nav = Navigator(androidx.navigation.compose.rememberNavController(), openPlayer = {})
            PrismTheme(settings(pictures), artworkColor = null) {
                CompositionLocalProvider(LocalContainer provides c, LocalNavigator provides nav) {
                    CollectionContent(CollectionType.DOWNLOADS, live, null, bottomPadding = bottomChrome) {}
                }
            }
        }
        compose.waitForIdle()
    }

    private fun assertEmptyMessageAboveBottomBar(label: String) {
        val page = compose.onRoot().getUnclippedBoundsInRoot()
        val visibleBottom = page.height - bottomChrome
        val title = compose.onNodeWithText("Nothing here yet").assertIsDisplayed().getUnclippedBoundsInRoot()
        val body = compose.onNodeWithText("Songs you add will show up here.").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue(
            "$label: 'Nothing here yet' (bottom ${title.bottom}) must sit above the mini player area (starts at $visibleBottom)",
            title.bottom <= visibleBottom,
        )
        assertTrue(
            "$label: empty body text (bottom ${body.bottom}) must sit above the mini player area (starts at $visibleBottom)",
            body.bottom <= visibleBottom,
        )
    }

    @Test
    fun emptyDownloadsMessageVisibleAboveMiniPlayerWithHeroHeader() {
        showEmptyDownloads(FullWidthPictures.PLAYLISTS)
        assertEmptyMessageAboveBottomBar("hero header")
    }

    @Test
    fun emptyDownloadsMessageVisibleAboveMiniPlayerWithStandardHeader() {
        showEmptyDownloads(FullWidthPictures.OFF)
        assertEmptyMessageAboveBottomBar("standard header")
    }
}
