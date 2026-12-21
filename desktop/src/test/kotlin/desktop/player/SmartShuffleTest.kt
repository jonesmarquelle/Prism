package desktop.player

import com.prism.music.data.model.Song
import com.prism.music.data.prefs.ExplicitContent
import com.prism.music.data.prefs.ShuffleButton
import desktop.player.DesktopPlayer.Companion.StartKind
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.random.Random

/**
 * Smart Shuffle on the desktop (the phone's: the shuffle button's third state, recommendations slipped in after every
 * three or four of the queue's own songs): the queue's rules, the button's steps, and the whole player with a stand-in
 * source of picks, silent.
 */
class SmartShuffleTest {
    private fun songs(vararg ids: String) = ids.map { Song(it, "Made-up $it") }
    private fun QueueModel.orderIds() = playOrder().map { entries[it].song.id }

    // ------------------------------------------------------------ the queue

    @Test fun picksGoAfterThreeThenFourOwnSongs() {
        val q = QueueModel(Random(7)).apply { set(songs("a", "b", "c", "d", "e", "f", "g", "h", "i", "j"), 0, shuffled = true) }
        val order = q.playOrder()
        // The playing song counts: two more make three (the first gap), then four.
        assertEquals(listOf(order[2], order[6]), q.smartAnchors())
    }

    @Test fun aPickGoesRightAfterItsSongInTheQueueAndThePlayOrder() {
        val q = QueueModel(Random(3)).apply { set(songs("a", "b", "c", "d", "e", "f", "g", "h"), 0, shuffled = true) }
        val anchors = q.smartAnchors()
        for (a in anchors.sortedDescending()) q.insertSmart(a, Song("r$a", "Made-up pick"))
        val ids = q.orderIds()
        for (a in anchors) {
            val anchorSong = listOf("a", "b", "c", "d", "e", "f", "g", "h")[a]
            assertEquals("the pick follows its song", "r$a", ids[ids.indexOf(anchorSong) + 1])
            assertEquals("next to it in the queue too", "r$a", q.entries[q.entries.indexOfFirst { it.song.id == anchorSong } + 1].song.id)
        }
        assertEquals(2, q.smartAdded)
        assertEquals("a", q.current?.song?.id)
        // No new place right before a pick: the next ones come later.
        assertTrue(q.smartAnchors().none { a -> q.entries.getOrNull(a + 1)?.smart == true })
    }

    @Test fun songsTheListenerLinedUpAreNotCountedNorSplit() {
        val q = QueueModel(Random(1)).apply { set(songs("a", "b", "c", "d", "e", "f", "g", "h"), 0, shuffled = true) }
        q.insertNext(songs("x", "y"))
        val anchors = q.smartAnchors()
        assertTrue("no pick among the queued songs", anchors.none { q.entries[it].queued })
        val order = q.playOrder()
        // a, x, y (queued: not counted), then two own songs make three.
        assertEquals(order[4], anchors.first())
    }

    @Test fun offTakesThePicksStillToComeButNotTheOnePlaying() {
        val q = QueueModel(Random(5)).apply { set(songs("a", "b", "c", "d", "e", "f", "g", "h", "i", "j"), 0, shuffled = true) }
        q.smartAnchors().sortedDescending().forEachIndexed { i, a -> q.insertSmart(a, Song("r$i", "Made-up pick")) }
        val first = q.playOrder().first { q.entries[it].smart }
        q.skipTo(first)
        assertTrue(q.current!!.smart)
        assertTrue(q.dropSmart())
        assertEquals("only the pick playing stays", 1, q.entries.count { it.smart })
        assertTrue(q.current!!.smart)
        assertEquals(q.entries.size, q.playOrder().toSet().size)
    }

    @Test fun aNewQueueForgetsThePicks() {
        val q = QueueModel().apply { set(songs("a", "b", "c", "d", "e"), 0, shuffled = true) }
        q.insertSmart(q.smartAnchors().first(), Song("r", "Made-up pick"))
        q.set(songs("a", "b"), 0)
        assertEquals(0, q.smartAdded)
        assertFalse(q.entries.any { it.smart })
    }

    // ------------------------------------------------------------ the button and a new list

    @Test fun theShuffleButtonStepsThroughSmartShuffleWhereAllowed() {
        val both = ShuffleButton.SHUFFLE_AND_SMART
        assertEquals(ShuffleMode.SHUFFLE, DesktopPlayer.nextShuffle(ShuffleMode.OFF, both, true))
        assertEquals(ShuffleMode.SMART, DesktopPlayer.nextShuffle(ShuffleMode.SHUFFLE, both, true))
        assertEquals(ShuffleMode.OFF, DesktopPlayer.nextShuffle(ShuffleMode.SMART, both, true))
        assertEquals("not for a radio or a search", ShuffleMode.OFF, DesktopPlayer.nextShuffle(ShuffleMode.SHUFFLE, both, false))
        assertEquals("Shuffle only", ShuffleMode.OFF, DesktopPlayer.nextShuffle(ShuffleMode.SHUFFLE, ShuffleButton.SHUFFLE_ONLY, true))
        assertEquals(ShuffleMode.OFF, DesktopPlayer.nextShuffle(ShuffleMode.SMART, ShuffleButton.SHUFFLE_ONLY, true))
    }

    @Test fun keepShuffleOnCarriesSmartShuffleToTheNextList() {
        val both = ShuffleButton.SHUFFLE_AND_SMART
        fun carry(was: ShuffleMode, keep: Boolean = true, kind: StartKind = StartKind.LIST, asked: Boolean = false, button: ShuffleButton = both, allowed: Boolean = true) =
            DesktopPlayer.carryShuffleMode(was, keep, kind, asked, button, allowed)
        assertEquals(ShuffleMode.SMART, carry(ShuffleMode.SMART))
        assertEquals("without Keep shuffle on, plain shuffle or none", ShuffleMode.OFF, carry(ShuffleMode.SMART, keep = false))
        assertEquals(ShuffleMode.SHUFFLE, carry(ShuffleMode.SMART, keep = false, asked = true))
        assertEquals("a list Smart Shuffle can't add to", ShuffleMode.SHUFFLE, carry(ShuffleMode.SMART, allowed = false))
        assertEquals(ShuffleMode.SHUFFLE, carry(ShuffleMode.SMART, button = ShuffleButton.SHUFFLE_ONLY))
        assertEquals(ShuffleMode.OFF, carry(ShuffleMode.SMART, kind = StartKind.RADIO))
        assertEquals(ShuffleMode.OFF, carry(ShuffleMode.OFF))
    }

    @Test fun smartShuffleIsForTheListenersOwnLists() {
        assertTrue(QueueSource(QueueSource.Kind.PLAYLIST, "p").smartAllowed)
        assertTrue(QueueSource(QueueSource.Kind.ALBUM, "a").smartAllowed)
        assertTrue(QueueSource(QueueSource.Kind.LIBRARY).smartAllowed)
        assertFalse(QueueSource(QueueSource.Kind.RADIO, "r").smartAllowed)
        assertFalse(QueueSource.NONE.smartAllowed)
        assertFalse(QueueSource(QueueSource.Kind.SINGLE, "s").smartAllowed)
    }

    // ------------------------------------------------------------ the player

    private val players = ArrayList<DesktopPlayer>()
    @After fun close() = players.forEach { it.close() }
    @Volatile private var prefs = PlayerPrefs()

    private fun await(what: String, timeoutMs: Long = 20_000, cond: () -> Boolean) {
        val until = System.currentTimeMillis() + timeoutMs
        while (!cond()) {
            if (System.currentTimeMillis() > until) throw AssertionError("timed out waiting for: $what")
            Thread.sleep(10)
        }
    }

    private val own = (1..10).map { Song("o$it", "Made-up own $it", durationSec = 30) }
    private val recs = (1..8).map { Song("r$it", "Made-up rec $it", durationSec = 30) } + Song("rx", "Made-up explicit", durationSec = 30, explicit = true)
    private val asked = CopyOnWriteArrayList<Set<String>>()

    private fun player(): DesktopPlayer {
        val tone = TestMedia.sine("smart", 48000, 0.0, 30.0, "opus")
        val files = (own + recs).associate { it.id to tone }
        return DesktopPlayer(
            PlayerTest.FileOpener(files), NullOutput(paced = true, speed = 4.0), initialVolume = 0f, tickMs = 50, watch = false,
            prefs = { prefs }, random = Random(11),
        ).also {
            it.smartSource = SmartSource { _, exclude -> asked += exclude; recs.filter { r -> r.id !in exclude } }
            players += it
            assertEquals("tests are silent", 0f, it.engine.volume)
        }
    }

    @Test fun theButtonTurnsSmartShuffleOnWithPicksAndOffTakesThemOut() {
        prefs = PlayerPrefs(explicit = ExplicitContent.SKIP)
        val p = player()
        p.playList(own, 0, QueueSource(QueueSource.Kind.PLAYLIST, "mine"))
        await("playing") { p.state.value.current?.id == "o1" }
        p.toggleShuffle()
        await("shuffle") { p.state.value.shuffle }
        assertFalse(p.state.value.smartShuffle)
        p.toggleShuffle()
        await("Smart Shuffle's picks") { p.state.value.smartShuffle && p.state.value.smartPicks.size == 2 }
        val s = p.state.value
        assertTrue("still shuffled", s.shuffle)
        assertTrue("picks are recommendations", s.smartPicks.all { s.queue[it].id.startsWith("r") })
        assertFalse("not one that may not play", s.queue.any { it.id == "rx" })
        assertTrue("the queue's songs aren't asked for again", asked.first().containsAll(own.map { it.id }))
        p.toggleShuffle()
        await("off") { !p.state.value.shuffle }
        assertFalse(p.state.value.smartShuffle)
        assertEquals("the picks went", own.map { it.id }, p.state.value.queue.map { it.id })
    }

    @Test fun shuffleOnlyAndOtherListsSkipSmartShuffle() {
        prefs = PlayerPrefs(shuffleButton = ShuffleButton.SHUFFLE_ONLY)
        val p = player()
        p.playList(own, 0, QueueSource(QueueSource.Kind.PLAYLIST, "mine"))
        await("playing") { p.state.value.current?.id == "o1" }
        p.toggleShuffle(); await("shuffle") { p.state.value.shuffle }
        p.toggleShuffle(); await("off") { !p.state.value.shuffle }
        assertFalse(p.state.value.smartShuffle)
        // A search's songs (not one of the listener's lists): on, then off.
        prefs = PlayerPrefs()
        p.playTapped(own, 0, QueueSource.NONE)
        p.toggleShuffle(); await("shuffle") { p.state.value.shuffle }
        p.toggleShuffle(); await("off") { !p.state.value.shuffle }
        assertTrue(asked.isEmpty())
    }
}
