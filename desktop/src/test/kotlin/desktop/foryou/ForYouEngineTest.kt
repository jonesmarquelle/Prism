package desktop.foryou

import com.prism.music.data.foryou.Discover
import com.prism.music.data.foryou.Excluded
import com.prism.music.data.foryou.Exclusions
import com.prism.music.data.foryou.ForYou
import com.prism.music.data.foryou.MadeForYou
import com.prism.music.data.foryou.RecFeedback
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The phone's mixing, run by the desktop's driver on a made-up week of plays, with YouTube made up too. */
class ForYouEngineTest {
    private val kit = ForYouTestKit()

    @After fun tearDown() = kit.close()

    private fun forYou(
        sources: FakeSources,
        disliked: Set<String> = emptySet(),
        ctx: android.content.Context = kit.context(),
        feedback: RecFeedback = RecFeedback(ctx),
        exclusions: Exclusions = Exclusions(ctx),
    ) = ForYou(kit.db, { sources }, ctx, feedback, exclusions, { disliked }, now = { kit.now }, zone = { kit.zone })

    @Test
    fun aWeekOfPlaysMakesDailyMixesAndTheTimeMixSavedInTheDatabase() {
        kit.weekOfPlays()
        val f = forYou(FakeSources())
        blocking { f.refresh() }

        val saved = blocking { kit.db.db.mixes().all() }.map { it.id }
        assertTrue("Daily Mix 1 saved: $saved", "daily:1" in saved)
        assertTrue("the evening mix saved: $saved", MadeForYou.TIME in saved)
        val mixes = f.mixes.value!!
        assertEquals("time-of-day first", MadeForYou.TIME, mixes.first().id)
        assertTrue("then the Daily Mixes in order", mixes.drop(1).map { it.id } == mixes.drop(1).map { it.id }.sortedBy { it.substringAfter(':').toInt() })
        val daily = mixes.first { it.id == "daily:1" }
        assertEquals("Daily Mix 1", daily.title)
        assertTrue("a Daily Mix has at least ten songs: ${daily.songs.size}", daily.songs.size >= 10)
        assertTrue("new songs are mixed in", daily.songs.any { it.id.startsWith("r-") || it.id.startsWith("x-") })
        assertTrue("songs the listener knows too", daily.songs.any { !it.id.startsWith("r-") && !it.id.startsWith("x-") })
        val time = mixes.first()
        assertTrue("named for the evening: ${time.title}", time.title.contains("evening"))
        // Never the same artist twice running.
        daily.songs.zipWithNext().forEach { (a, b) -> assertFalse("${a.id} then ${b.id}", a.primaryArtist.equals(b.primaryArtist, true)) }
    }

    @Test
    fun dislikedSongsAndExcludedArtistsNeverAppear() {
        val byArtist = kit.weekOfPlays()
        val sources = FakeSources()
        val hated = kit.song("hate1", "New r1")
        val blockedNew = Song("evil1", "Made-up evil", listOf(ArtistRef("Band Z", "UC-Band Z")), durationSec = 200)
        sources.extra = listOf(hated, blockedNew)
        val ctx = kit.context()
        val exclusions = Exclusions(ctx)
        exclusions.setArtist(Excluded("UC-Band C", "Band C"), true)
        exclusions.setArtist(Excluded("UC-Band Z", "Band Z"), true)
        val disliked = setOf("hate1", byArtist.getValue("Band A")[0].id, byArtist.getValue("Band A")[1].id)
        val f = forYou(sources, disliked, ctx, exclusions = exclusions)
        blocking { f.refresh() }

        val all = f.mixes.value!!.flatMap { it.songs }
        assertTrue("mixes were made", all.isNotEmpty())
        assertTrue("no disliked song", all.none { it.id in disliked })
        assertTrue("no song by an excluded artist", all.none { it.primaryArtist == "Band C" || it.primaryArtist == "Band Z" })
    }

    @Test
    fun aNewListenerWithNoPlaysGetsNothingAndNoError() {
        val sources = FakeSources()
        val f = forYou(sources)
        blocking { f.refresh() }
        assertEquals(emptyList<Any>(), f.mixes.value)
        assertTrue(blocking { kit.db.db.mixes().all() }.isEmpty())
        assertEquals("YouTube wasn't asked", 0, sources.asked.get())
    }

    @Test
    fun dailyMixesAreMadeOnceADayEvenAfterARestart() {
        kit.weekOfPlays()
        val first = FakeSources()
        blocking { forYou(first).refresh() }
        assertTrue(first.asked.get() > 0)

        // Prism restarted the same evening: the day's mixes stay as they are.
        val again = FakeSources()
        val f = forYou(again, ctx = kit.context())
        blocking { f.refresh() }
        assertEquals("nothing asked again the same day", 0, again.asked.get())
        assertNotNull(f.mixes.value!!.firstOrNull { it.id == "daily:1" })

        // The next morning: new Daily Mixes, and a morning mix's turn (no morning plays, so none).
        kit.now += 14 * 3_600_000L
        val tomorrow = FakeSources()
        blocking { forYou(tomorrow, ctx = kit.context()).refresh() }
        assertTrue("made again the next day", tomorrow.asked.get() > 0)
    }

    @Test
    fun feedbackAndExclusionsSurviveARestart() {
        val ctx = kit.context()
        RecFeedback(ctx).apply {
            served(listOf("s1"))
            skipped("s2", "Band A")
        }
        Exclusions(ctx).apply {
            setArtist(Excluded("UC-Band C", "Band C"), true)
            setSong(Excluded("s3", "Made-up s3"), true)
        }

        val again = kit.context()
        val fb = RecFeedback(again)
        assertEquals(0, fb.servedDaysAgo("s1"))
        assertTrue("skipped from a recommendation: left out", fb.turnedDown("s2", known = false))
        val ex = Exclusions(again)
        assertTrue(ex.isArtistExcluded(null, "band c"))
        assertTrue(ex.isSongExcluded("s3"))
        assertTrue(ex.blocks(kit.song("x", "Band C")))
    }

    @Test
    fun newToYouIsMadeFromSongsNeverHeard() {
        val byArtist = kit.weekOfPlays()
        val sources = FakeSources(newArtists = 20)
        val ctx = kit.context()
        val f = forYou(sources, ctx = ctx)
        val d = Discover(kit.db, f, { sources }, ctx, now = { kit.now }, zone = { kit.zone })
        blocking { d.refresh(Discover.NEW) }

        val mix = d.mixes.value[Discover.NEW]
        assertNotNull("New to you made", mix)
        val heard = byArtist.values.flatten().map { it.id }.toSet()
        assertTrue("at least ten songs: ${mix!!.songs.size}", mix.songs.size >= 10)
        assertTrue("nothing heard before", mix.songs.none { it.id in heard })
        assertFalse("not part of Made for you", f.mixes.value.orEmpty().any { it.id == Discover.NEW })
    }
}
