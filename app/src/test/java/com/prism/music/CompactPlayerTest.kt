package com.prism.music

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.DpRect
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ApplicationProvider
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.AppSettings
import com.prism.music.playback.QueueKind
import com.prism.music.playback.QueueSource
import com.prism.music.ui.LocalNavigator
import com.prism.music.ui.Navigator
import com.prism.music.ui.player.NowPlayingScreen
import com.prism.music.ui.theme.LocalContainer
import com.prism.music.ui.theme.LocalWindowLayout
import com.prism.music.ui.theme.PrismTheme
import com.prism.music.ui.theme.WindowLayout
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * 1.8.9.6 I291 / I323 (#809): the player on a Razr's cover screen, about 400 x 400 dp and upright. 1.8.9.5's near-square
 * rule is for landscape, so this screen ran the phone's column in 400 dp: a 54 dp cover, the title laid over the progress
 * bar, its heart and menu buttons over the bar, the lyrics panel squeezed to nothing. [WindowLayout.compact] gives it a
 * column that fits.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w400dp-h406dp-xhdpi")
class CompactPlayerTest {
    @get:Rule val compose = createComposeRule()

    private val app get() = ApplicationProvider.getApplicationContext<PrismApp>()
    private val c get() = app.container
    private lateinit var player: ExoPlayer
    private val track = Song("s0000000001", "You Spin Me Round (Like a Record)", listOf(ArtistRef("Ninja Sex Party")), durationSec = 245)

    @Before fun setUp() {
        runBlocking { c.settings.editNow { it.clear() } }
        player = ExoPlayer.Builder(app).build()
        c.player.testPlayer = player
        c.player.playQueue(listOf(track), 0, QueueSource(QueueKind.LIBRARY, "Songs"))
        c.player.refreshForTest()
    }

    @After fun tearDown() {
        c.player.testPlayer = null
        player.release()
        runBlocking { c.settings.editNow { it.clear() } }
    }

    private fun settled(until: (AppSettings) -> Boolean) = runBlocking { withTimeout(10_000) { c.settings.flow.first(until) } }

    private fun show(window: WindowLayout) {
        compose.setContent {
            val nav = Navigator(androidx.navigation.compose.rememberNavController(), openPlayer = {})
            PrismTheme(c.settings.current, artworkColor = null) {
                CompositionLocalProvider(LocalContainer provides c, LocalNavigator provides nav, LocalWindowLayout provides window) {
                    Box(Modifier.fillMaxSize().testTag("playerScreenRoot")) { NowPlayingScreen(onCollapse = {}) }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun bounds(tag: String): DpRect? =
        if (compose.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().isEmpty()) null
        else compose.onNodeWithTag(tag, useUnmergedTree = true).getBoundsInRoot()

    private fun overlap(a: DpRect, b: DpRect) = a.left < b.right && b.left < a.right && a.top < b.bottom && b.top < a.bottom

    /** The parts the player draws one above the other, in order, that are on screen now. */
    private fun column(): List<Pair<String, DpRect>> = listOf("playerCover", "playerTitleRow", "playerDeck").mapNotNull { t -> bounds(t)?.let { t to it } }

    private fun assertFits(window: WindowLayout) {
        show(window)
        val root = bounds("playerScreenRoot")!!
        val parts = column()
        for (i in parts.indices) for (j in i + 1 until parts.size) {
            assertFalse("${parts[i].first} ${parts[i].second} overlaps ${parts[j].first} ${parts[j].second} in ${window.widthDp}x${window.heightDp}", overlap(parts[i].second, parts[j].second))
        }
        val title = bounds("playerTitleRow")!!
        assertTrue("the title row keeps its height (a squeezed one is 0): $title", title.bottom.value - title.top.value >= 40f)
        val bar = bounds("progressBar")!!
        assertTrue("the progress bar ($bar) sits under the title ($title)", bar.top >= title.bottom)
        assertTrue("the title stays on screen: $title in $root", title.top >= root.top && title.bottom <= root.bottom)
        assertTrue("the deck stays on screen", bounds("playerDeck")!!.bottom.value <= root.bottom.value + 0.5f)
        bounds("playerCover")?.let { cover ->
            val share = cover.bottom.value - cover.top.value
            assertTrue("the cover (${share}dp) is at most 45% of the ${window.heightDp}dp window", share <= window.heightDp * 0.45f + 0.5f)
            assertTrue("the cover is above the title", cover.bottom <= title.top)
        }
    }

    @Test fun compactIsAboutSmallUprightWindows() {
        assertTrue("a Razr cover screen, 400 x 406", WindowLayout(400, 406, false).compact)
        assertTrue("the same app made smaller to clear the cameras, 400 x 291", WindowLayout(400, 291, false).compact)
        assertTrue("a Flip's cover screen on its side, 374 x 360", WindowLayout(374, 360, true).compact)
        assertFalse("a phone", WindowLayout.PHONE.compact)
        assertFalse("a phone on its side keeps its wide player", WindowLayout(860, 400, true).compact)
        assertFalse("a tall narrow window", WindowLayout(400, 420, false).compact)
        assertFalse("a wide one", WindowLayout(480, 400, false).compact)
        assertTrue("very short", WindowLayout(400, 291, false).compactTight)
        assertFalse("not that short", WindowLayout(400, 406, false).compactTight)
    }

    @Test fun razrCoverScreenFits() = assertFits(WindowLayout(400, 406, false))

    @Test fun razrCoverScreenFitsWithTheVolumeBarOn() {
        c.settings.setHideVolumeBar(false)
        settled { !it.hideVolumeBar }
        assertFits(WindowLayout(400, 406, false))
        assertTrue("the volume bar is one of the rows a compact window drops", bounds("volumeBar") == null)
    }

    @Config(qualifiers = "w400dp-h291dp-xhdpi")
    @Test fun theSmallerAppModeFits() = assertFits(WindowLayout(400, 291, false))

    @Config(qualifiers = "w400dp-h860dp-xhdpi")
    @Test fun aPhoneKeepsItsPlayer() {
        // Not a compact window: the cover is as big as the room allows and the volume row stays.
        c.settings.setHideVolumeBar(false)
        settled { !it.hideVolumeBar }
        show(WindowLayout.PHONE)
        val cover = bounds("playerCover")!!
        assertTrue("the phone's cover is the large one: $cover", cover.bottom.value - cover.top.value > 150f)
        assertTrue("the phone keeps its volume bar", bounds("volumeBar") != null)
    }

    /** The title and the artist, one above the other: the artist's top at or below the title's bottom (a squeezed row draws both at one spot). */
    private fun assertCreditsStack(window: WindowLayout) {
        show(window)
        val title = bounds("playerTitle")!!
        val artist = bounds("playerArtist")!!
        assertTrue("the artist $artist sits under the title $title in ${window.widthDp}x${window.heightDp}", artist.top.value >= title.bottom.value - 0.5f)
        assertTrue("the title has height: $title", title.bottom.value - title.top.value >= 10f)
    }

    /** I324 (Reddit): a phone on its side, about 800 x 360 dp. */
    @Config(qualifiers = "w800dp-h360dp-land-xhdpi")
    @Test fun aPhoneOnItsSideStacksTitleAndArtist() = assertCreditsStack(WindowLayout(800, 360, true))

    /** I324: the same short, wide window drawn with the phone's column (what the reporter's screenshot shows). */
    @Config(qualifiers = "w800dp-h360dp-land-xhdpi")
    @Test fun aShortWideWindowInTheColumnStacksTitleAndArtist() = assertCreditsStack(WindowLayout(800, 360, false))

    @Test fun aShortWideWindowIsSidewaysWhateverTheOrientationFlagSays() {
        assertTrue(WindowLayout(800, 360, false).shortLandscape)
        assertTrue(WindowLayout(800, 360, false).widePlayer)
        assertFalse("an upright phone", WindowLayout(400, 860, false).shortLandscape)
        assertFalse("a Razr cover screen", WindowLayout(400, 406, false).shortLandscape)
    }

    /** The picture to look at: app/build/compact-player/. */
    @Test fun rendersTheCompactPlayer() = render("razr-400x406", 406)

    @Config(qualifiers = "w400dp-h291dp-xhdpi")
    @Test fun rendersTheSmallerAppMode() = render("razr-small-400x291", 291)

    private fun render(name: String, height: Int) {
        show(WindowLayout(400, height, false))
        val bmp: Bitmap = compose.onNodeWithTag("playerScreenRoot").captureToImage().asAndroidBitmap()
        val dir = File("build/compact-player").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("wrote ${File(dir, "$name.png").absolutePath}")
        assertEquals(true, File(dir, "$name.png").exists())
    }
}
