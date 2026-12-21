package com.prism.music

import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.prism.music.data.model.PlaylistItem
import com.prism.music.ui.components.Playable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * #407 (1.8.8.5): a playlist's "Add to Home screen" pins an icon whose intent starts that playlist playing (Samsung
 * Routines can run app shortcuts too). The intent goes to Prism's own screen with the playlist's id, and handing that
 * link to the screen plays exactly that playlist.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PlaylistShortcutTest {
    private val context get() = ApplicationProvider.getApplicationContext<android.app.Application>()

    @Test
    fun theShortcutsIntentCarriesThePlaylistToPrismsScreen() {
        val item = PlaylistItem("VLPLabc_123-x", "Morning run", "", null)
        val intent = AppShortcuts.playIntent(context, item)
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals(PrismActivity::class.java.name, intent.component?.className)
        val uri = intent.data!!
        assertEquals("prism", uri.scheme)
        assertEquals(AppShortcuts.PLAY_HOST, uri.host)
        assertEquals("VLPLabc_123-x", uri.getQueryParameter("list"))
        assertEquals("Morning run", uri.getQueryParameter("title"))
    }

    @Test
    fun thePinnedShortcutUsesThatIntent() {
        val item = PlaylistItem("prism:1234-abcd", "Mine", "", null)
        val info = AppShortcuts.pinShortcut(context, item)
        assertEquals("Mine", info.shortLabel.toString())
        assertEquals(AppShortcuts.playLink(item), info.intent.data)
        assertEquals(PrismActivity::class.java.name, info.intent.component?.className)
    }

    @Test
    fun handlingTheLinkStartsThatPlaylist() {
        val item = PlaylistItem("RDCLAK5uy_abc", "Chill", "", null, isMix = false)
        val uri = AppShortcuts.playIntent(context, item).data!!
        var played: Pair<Playable, String>? = null
        assertTrue(AppShortcuts.startFrom(uri) { target, title -> played = target to title })
        val (target, title) = played!!
        assertEquals("Chill", title)
        val started = (target as Playable.Of).item as PlaylistItem
        assertEquals("RDCLAK5uy_abc", started.id)
        assertFalse(started.isMix)
    }

    @Test
    fun aMixKeepsWhatYouTubeNeedsToStartIt() {
        val item = PlaylistItem("RDAMVMxyz", "Radio", "", null, isMix = true, seedVideoId = "dQw4w9WgXcQ", params = "wAEB")
        val back = AppShortcuts.playlistIn(AppShortcuts.playLink(item))!!
        assertEquals(item.copy(subtitle = "", thumbnail = null), back)
    }

    @Test
    fun otherLinksAndOddIdsAreNotPlayed() {
        var played = false
        assertFalse(AppShortcuts.startFrom(Uri.parse("prism://liked")) { _, _ -> played = true })
        assertFalse(AppShortcuts.startFrom(Uri.parse("prism://play")) { _, _ -> played = true })
        assertFalse(AppShortcuts.startFrom(Uri.parse("prism://play?list=" + Uri.encode("../../x y"))) { _, _ -> played = true })
        assertFalse(played)
        assertNull(AppShortcuts.playlistIn(Uri.parse("https://music.youtube.com/playlist?list=PLabc")))
    }
}
