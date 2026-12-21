package com.prism.music

import com.prism.music.data.foryou.RadioTopUp
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.OwnInMix
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * #461 (1.8.8.5): "When the queue ends: Yours and new" mixes your own songs in with the new ones. "Your music in the
 * mix: Some" keeps today's share (about two in five); "A little" makes it about one in five, still spread through the
 * batch rather than bunched at its end.
 */
class OwnInMixTest {
    private fun song(id: String, artist: String) = Song(id = id, title = "Song $id", artists = listOf(ArtistRef(artist, null)), durationSec = 200)
    // Every song by a different artist, so the one-artist limits don't shape the batch.
    private val mine = (1..50).map { song("mine$it", "Own artist $it") }
    private val youtube = (1..50).map { song("new$it", "New artist $it") }
    private val rules = RadioTopUp.Rules(emptySet(), emptySet(), turnedDown = { false }, allowed = { true })

    private fun ownIn(batch: List<Song>) = batch.count { it.id.startsWith("mine") }

    @Test fun someIsAsBefore() {
        val batch = RadioTopUp.batch(mine, youtube, songRadio = false, rules = rules)
        assertEquals(RadioTopUp.BATCH, batch.size)
        assertEquals("two in five of 25", 10, ownIn(batch))
    }

    @Test fun aLittleIsAboutOneInFive() {
        val batch = RadioTopUp.batch(mine, youtube, songRadio = false, rules = rules, littleOwn = true)
        assertEquals(RadioTopUp.BATCH, batch.size)
        val own = ownIn(batch)
        assertTrue("at most one in five: $own of ${batch.size}", own <= batch.size / 5)
        assertTrue("still some of yours: $own", own >= 4)
        // Spread through it: one of yours in each fifth of the batch.
        batch.chunked(5).forEachIndexed { i, five -> assertEquals("fifth $i: ${five.map { it.id }}", 1, ownIn(five)) }
    }

    @Test fun twoBatchesInARowKeepTheShare() = kotlinx.coroutines.runBlocking {
        // Through the top-up as autoplay calls it, page after page: 50 songs added, about ten of them yours.
        val first = RadioTopUp.next(RadioTopUp.Page(youtube.take(25), "more"), "seed", null, mine.take(25), songRadio = false, rules = rules, littleOwn = true)
        val second = RadioTopUp.next(RadioTopUp.Page(youtube.drop(25), null), "seed", "more", mine.drop(25), songRadio = false, rules = rules, littleOwn = true)
        val all = first.add + second.add
        assertEquals(50, all.size)
        assertTrue("${ownIn(all)} of 50", ownIn(all) <= 10)
    }

    @Test fun someAsPrismComes() = assertEquals(OwnInMix.SOME, AppSettings().behavior.ownInMix)

    @Test fun aSongRadioIsLeftAlone() {
        // A song's radio (Quick picks, "Radio") is YouTube's whatever this says.
        val batch = RadioTopUp.batch(mine, youtube, songRadio = true, rules = rules, littleOwn = true)
        assertEquals(0, ownIn(batch))
    }
}
