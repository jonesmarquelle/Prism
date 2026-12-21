package com.prism.music

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.prism.music.data.foryou.AiSongs
import com.prism.music.data.foryou.Exclusions
import com.prism.music.data.foryou.Excluded
import com.prism.music.data.innertube.AiArtistList
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.AppSettings
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * I335 (1.9.0): "Skip AI-made songs". Off by default; with it on, a song whose artist's channel is on the bundled list is
 * blocked where "Don't play this artist" is ([Exclusions.blocks]); YouTube's label is asked for once per song; "Allow
 * this artist" puts a wrong flag back. On the old code there is no `AiSongs` and `skipAiSongs` doesn't exist (they fail to compile).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class AiSongsTest {
    private val aiId = "UC" + "a".repeat(22)
    private val humanId = "UC" + "h".repeat(22)
    private val ai = Song("ai1", "Walk", listOf(ArtistRef("Bot", aiId)))
    private val human = Song("h1", "Cruel", listOf(ArtistRef("Swift", humanId)))
    private val list = AiArtistList(setOf(aiId))

    private fun exclusions(on: Boolean, asked: MutableList<String> = mutableListOf(), answer: Boolean? = true): Exclusions {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ctx.getSharedPreferences("exclusions", Context.MODE_PRIVATE).edit().clear().commit()
        val ex = Exclusions(ctx)
        ex.aiSongs = AiSongs({ on }, { list }, { ex.aiAllowed.value }, { id -> asked += id; answer })
        return ex
    }

    @Test fun offByDefault() = assertFalse(AppSettings().behavior.skipAiSongs)

    @Test fun withTheSwitchOffNothingIsBlocked() {
        val ex = exclusions(on = false)
        assertFalse(ex.blocks(ai))
    }

    @Test fun anArtistOnTheListIsBlockedLikeAnExcludedArtist() {
        val ex = exclusions(on = true)
        assertTrue(ex.blocks(ai))
        assertFalse(ex.blocks(human))
        // It's not a choice of the listener's: their taste still counts a play of it, and their own list stays empty.
        assertFalse(ex.blocksByChoice(ai))
        assertFalse(ex.outOfTaste(ai, null))
        assertTrue(ex.artists.value.isEmpty())
    }

    @Test fun allowThisArtistPutsAWrongFlagBackAndIsKept() {
        val ex = exclusions(on = true)
        assertTrue(ex.aiSongs!!.offersAllow(aiId))
        assertFalse(ex.aiSongs!!.offersAllow(humanId))
        ex.setAiAllowed(Excluded(aiId, "Bot"), true)
        assertFalse(ex.blocks(ai))
        // Kept on the phone: a fresh Exclusions reads it back.
        assertEquals(listOf(aiId), Exclusions(ApplicationProvider.getApplicationContext<Context>()).aiAllowed.value.map { it.id })
        ex.setAiAllowed(Excluded(aiId, "Bot"), false)
        assertTrue(ex.blocks(ai))
    }

    @Test fun theMenuEntryOnlyShowsWithTheSwitchOn() = assertFalse(exclusions(on = false).aiSongs!!.offersAllow(aiId))

    @Test fun aSongsLabelIsAskedForOnceAndRemembered() = runBlocking {
        val asked = mutableListOf<String>()
        val ex = exclusions(on = true, asked)
        assertTrue(ex.aiSongs!!.labelled(human))
        assertTrue(ex.aiSongs!!.labelled(human))
        assertEquals(listOf("h1"), asked)
    }

    @Test fun aFailedAskIsNotRepeatedEither() = runBlocking {
        val asked = mutableListOf<String>()
        val ex = exclusions(on = true, asked, answer = null)
        assertFalse(ex.aiSongs!!.labelled(human))
        assertFalse(ex.aiSongs!!.labelled(human))
        assertEquals(1, asked.size)
    }

    @Test fun nothingIsAskedWithTheSwitchOffOrForAnAllowedArtist() = runBlocking {
        val asked = mutableListOf<String>()
        assertFalse(exclusions(on = false, asked).aiSongs!!.labelled(human))
        val ex = exclusions(on = true, asked)
        ex.setAiAllowed(Excluded(humanId, "Swift"), true)
        assertFalse(ex.aiSongs!!.labelled(human))
        assertTrue("no request at all", asked.isEmpty())
    }

    @Test fun theBundledListShipsAndReadsAsChannelIds() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val text = ctx.assets.open("ai_artists.txt").use { it.readBytes().decodeToString() }
        val parsed = AiArtistList.parse(text)
        assertTrue("${parsed.size} channels", parsed.size > 1000)
        assertTrue(text.lineSequence().first().contains("CC BY 4.0"))
        assertNotNull(ctx.assets.open("licenses/soul_over_ai.txt"))
    }
}
