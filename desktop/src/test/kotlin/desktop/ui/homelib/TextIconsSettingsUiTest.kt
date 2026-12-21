package desktop.ui.homelib

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.prism.music.data.model.CollectionKind
import com.prism.music.data.model.CollectionPage
import com.prism.music.data.prefs.AppSettings
import desktop.ui.components.DesktopImageLoader
import desktop.ui.components.LocalDesktopImageLoader
import desktop.ui.components.PlayOutlinedKey
import desktop.ui.components.SongActions
import desktop.ui.components.SongLinks
import desktop.ui.components.SongMenuButton
import desktop.ui.components.VideoCovers
import desktop.ui.homelib.HomeLibKit.song
import desktop.ui.player.PlayerTestKit
import desktop.ui.screens.PlaylistScreen
import desktop.ui.theme.PrismDesktopTheme
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Rect
import org.jetbrains.skia.Surface
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * Text & icons (square covers for videos, the outlined Play button), Theme & colors' "Playing song in the page's color",
 * and Accounts & sharing's "Links you share" on the desktop.
 */
class TextIconsSettingsUiTest {
    @get:Rule val rule = createComposeRule()

    private var s by mutableStateOf(AppSettings())
    private fun set(edit: AppSettings.() -> AppSettings) { s = s.edit(); rule.waitForIdle() }

    private val songs = (1..3).map { song(200 + it) }

    private fun playlist(playing: String? = null, loader: DesktopImageLoader? = null) {
        val source = FakeSource(onPlaylist = { id -> CollectionPage(id, CollectionKind.PLAYLIST, "Made-up list", "You", thumbnail = "https://covers.test/list.png", songs = songs) })
        rule.setContent {
            CompositionLocalProvider(LocalDesktopImageLoader provides loader) {
                PrismDesktopTheme(settings = s, systemDark = false) {
                    PlaylistScreen("pl1", "Made-up list", source, onPlaySongs = { _, _ -> }, onNavigate = {}, playingId = playing)
                }
            }
        }
        rule.waitForIdle()
    }

    @Test
    fun playButtonIsOutlinedWhenPicked() {
        playlist()
        fun outlined() = rule.onNodeWithTag("playlist_play").fetchSemanticsNode().config[PlayOutlinedKey]
        assertEquals(false, outlined())
        set { copy(shapes = shapes.copy(playOutlined = true)) }
        assertEquals(true, outlined())
    }

    @Test
    fun playingSongTakesThePagesColorWhenPicked() {
        playlist(playing = songs[1].id, loader = PlayerTestKit.imageLoader())
        rule.onNodeWithTag("page_color_title", useUnmergedTree = true).assertDoesNotExist()
        set { copy(view = view.copy(playingInPageColor = true)) }
        rule.waitUntil(5_000) {
            rule.onAllNodes(androidx.compose.ui.test.hasTestTag("page_color_title"), useUnmergedTree = true).fetchSemanticsNodes().size == 1
        }
    }

    @Test
    fun copyLinkFollowsLinksYouShare() {
        val copied = mutableListOf<String>()
        val actions = SongActions(enabled = true, copyText = { copied += it })
        rule.setContent {
            PrismDesktopTheme(settings = s, systemDark = false) {
                SongMenuButton(song(7), actions, expanded = true, onExpandedChange = {})
            }
        }
        rule.waitForIdle()
        rule.onNodeWithTag("song_menu_copy_link").performClick()
        set { copy(shareYoutubeLinks = true) }
        rule.onNodeWithTag("song_menu_copy_link").performClick()
        rule.waitForIdle()
        assertEquals(listOf("https://music.youtube.com/watch?v=${song(7).id}", "https://youtu.be/${song(7).id}"), copied)
        assertEquals("https://youtu.be/abc", SongLinks.of("abc", youtube = true))
    }

    /** A 4:3 video frame (480 × 360) with black bars above and below a 16:9 picture. */
    private fun letterboxed(): ByteArray {
        val surface = Surface.makeRasterN32Premul(480, 360)
        val c = surface.canvas
        c.clear(org.jetbrains.skia.Color.BLACK)
        c.drawRect(Rect.makeXYWH(0f, 45f, 480f, 270f), Paint().apply { color = org.jetbrains.skia.Color.makeRGB(40, 160, 220) })
        return surface.makeImageSnapshot().encodeToData(EncodedImageFormat.PNG)!!.bytes
    }

    @Test
    fun squareVideoCoversLoseTheirBars() {
        assertArrayEquals("the phone's rule: the 16:9 picture inside", intArrayOf(0, 45, 480, 315), run {
            val img = org.jetbrains.skia.Image.makeFromEncoded(letterboxed())
            val bmp = org.jetbrains.skia.Bitmap.makeFromImage(img)
            VideoCovers.content(IntArray(480 * 360) { bmp.getColor(it % 480, it / 480) }, 480, 360)
        })
        val loader = DesktopImageLoader(
            OkHttpClient.Builder().addInterceptor { chain ->
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .body(letterboxed().toResponseBody("image/png".toMediaType())).build()
            }.build(),
        )
        val video = "https://i.ytimg.com/vi/made-up/hqdefault.jpg"
        val plain = runBlocking { loader.load(video, squareVideo = false) }!!
        val square = runBlocking { loader.load(video, squareVideo = true) }!!
        assertEquals(360, plain.height)
        assertEquals("bars trimmed", 270, square.height)
        // Only video frames are touched: a cover keeps its edges.
        assertEquals(360, runBlocking { loader.load("https://lh3.googleusercontent.com/made-up", squareVideo = true) }!!.height)
        assertTrue(VideoCovers.isVideoFrame(video))
    }
}
