package desktop.blend

import android.content.FilePrefs
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.prism.music.data.blend.BlendCode
import com.prism.music.data.blend.CodeArtist
import com.prism.music.data.blend.CodeSong
import com.prism.music.data.blend.TasteCode
import com.prism.music.data.model.Song
import desktop.ui.blend.BlendDetailScreen
import desktop.ui.blend.BlendScreen
import desktop.ui.blend.BlendTags
import desktop.ui.state.Route
import desktop.ui.theme.PrismDesktopTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BlendTest {
    @get:Rule
    val temp = TemporaryFolder()

    @get:Rule
    val rule = createComposeRule()

    private fun sampleBlends(name: String = "Alex"): DesktopBlends {
        val prefs = FilePrefs(temp.newFile("blend-${System.nanoTime()}.json"))
        return DesktopBlends(
            storage = InMemoryBlendStorage(),
            prefs = prefs,
            defaultDisplayName = { name },
            tasteLoader = {
                DesktopBlends.TasteSnapshot(
                    artists = listOf(
                        CodeArtist("UCartist00000000000001", "Shared Band", 90),
                        CodeArtist("UCartist00000000000002", "Alex Solo", 60),
                    ),
                    songs = listOf(
                        CodeSong("sharedSong1", "Common Ground", "Shared Band", "UCartist00000000000001", 95),
                        CodeSong("alexSong001", "Late Night Desk", "Alex Solo", "UCartist00000000000002", 70),
                    ),
                    genres = mapOf("Indie" to 60, "Electronic" to 40),
                )
            },
        )
    }

    private fun friendCodeText(who: String = "friend-who-1", name: String = "Sam"): String =
        BlendCode.encode(
            TasteCode(
                who = who,
                name = name,
                artists = listOf(
                    CodeArtist("UCartist00000000000001", "Shared Band", 85),
                    CodeArtist("UCartist00000000000003", "Sam Favorite", 75),
                ),
                songs = listOf(
                    CodeSong("sharedSong1", "Common Ground", "Shared Band", "UCartist00000000000001", 80),
                    CodeSong("samSong0001", "Morning Coffee", "Sam Favorite", "UCartist00000000000003", 90),
                ),
                genres = mapOf("Indie" to 70, "Jazz" to 30),
            ),
        )

    @Test
    fun encodesOwnCodeImportsFriendRejectsInvalidAndSelf() = runBlocking {
        val blends = sampleBlends()
        val myEncoded = blends.encodeMyCode()
        assertTrue(myEncoded.startsWith(BlendCode.PREFIX))

        assertEquals(DesktopBlends.ImportResult.NotACode, blends.importCode("hello world"))
        assertEquals(DesktopBlends.ImportResult.Yours, blends.importCode(myEncoded))

        val friendCode = friendCodeText()
        val first = blends.importCode(friendCode) as DesktopBlends.ImportResult.Added
        assertEquals("friend-who-1", first.who)
        assertEquals("Sam", first.name)
        assertEquals(false, first.updated)

        val second = blends.importCode(friendCode) as DesktopBlends.ImportResult.Added
        assertEquals(true, second.updated)

        val stored = blends.get("friend-who-1")
        assertNotNull(stored)
        val computed = blends.blendOf(stored!!)
        assertNotNull(computed)
        assertTrue("Expected positive match score", computed!!.match > 0)
        assertTrue("Expected Shared Band in sharedArtists", "Shared Band" in computed.sharedArtists)
        assertEquals(3, computed.songs.size)

        blends.remove("friend-who-1")
        assertNull(blends.get("friend-who-1"))
    }

    @Test
    fun blendScreenShowsQrCopiesCodeAndImportsPastedFriendCode() {
        val blends = sampleBlends()
        val friendCode = friendCodeText()
        var copiedText = ""
        var navigated: Route? = null

        rule.setContent {
            PrismDesktopTheme {
                BlendScreen(
                    blends = blends,
                    onNavigate = { navigated = it },
                    onCopy = { copiedText = it },
                    onPaste = { friendCode },
                )
            }
        }
        rule.waitForIdle()

        rule.onNodeWithTag(BlendTags.SCREEN).assertIsDisplayed()
        rule.onNodeWithTag(BlendTags.QR).assertIsDisplayed()

        rule.onNodeWithTag(BlendTags.COPY_CODE).performClick()
        rule.waitForIdle()
        assertTrue("Expected copied text to be a PRISMBLEND1 code", copiedText.startsWith(BlendCode.PREFIX))

        rule.onNodeWithTag(BlendTags.PASTE_INPUT).performTextInput(friendCode)
        rule.onNodeWithTag(BlendTags.MAKE_BLEND).performClick()
        rule.waitForIdle()

        rule.onNodeWithTag("${BlendTags.LIST_ITEM}friend-who-1").assertIsDisplayed()
        rule.onNodeWithTag("${BlendTags.LIST_ITEM}friend-who-1").performClick()
        rule.waitForIdle()
        assertEquals(Route.BlendDetail("friend-who-1"), navigated)
    }

    @Test
    fun blendDetailScreenPlaysAndRemovesBlend() {
        val blends = sampleBlends()
        runBlocking { blends.importCode(friendCodeText()) }

        var played: List<Song> = emptyList()
        var wentBack = false

        rule.setContent {
            PrismDesktopTheme {
                BlendDetailScreen(
                    who = "friend-who-1",
                    blends = blends,
                    onPlaySongs = { songs, _ -> played = songs },
                    onShuffleSongs = {},
                    onBack = { wentBack = true },
                )
            }
        }
        rule.waitForIdle()

        rule.onNodeWithTag(BlendTags.DETAIL).assertIsDisplayed()
        rule.onNodeWithTag(BlendTags.DETAIL_MATCH).assertIsDisplayed()
        rule.onNodeWithTag(BlendTags.DETAIL_PLAY).performClick()
        rule.waitForIdle()
        assertEquals(3, played.size)

        rule.onNodeWithTag(BlendTags.DETAIL_REMOVE).performClick()
        rule.waitForIdle()
        assertTrue(wentBack)
        assertNull(runBlocking { blends.get("friend-who-1") })
    }
}
