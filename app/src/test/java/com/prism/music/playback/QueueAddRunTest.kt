package com.prism.music.playback

import android.os.Bundle
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import androidx.test.core.app.ApplicationProvider
import com.prism.music.PrismApp
import com.prism.music.data.meta.PairSource
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.AddToQueue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController

/**
 * 1.8.9 (I147, #699): after about five songs Add to queue put the next one in front, the earlier ones listed below
 * "Next in queue" as if Autoplay's (two "Autoplay" headings). The queue's headings only hold while every added song
 * still reads as added, so one that stopped doing so took all those after it along.
 */
@RunWith(RobolectricTestRunner::class)
class QueueAddRunTest {
    private val app get() = ApplicationProvider.getApplicationContext<PrismApp>()
    private val c get() = app.container
    private var service: ServiceController<PlaybackService>? = null
    private var own: ExoPlayer? = null

    private val list = (0 until 4).map { Song("list$it", "List $it") }
    private val auto = (0 until 5).map { Song("auto$it", "Auto $it") }
    private val added = (0 until 7).map { Song("add$it", "Added $it") }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun waitFor(what: String, ok: () -> Boolean) {
        val until = System.currentTimeMillis() + 15_000
        while (!ok()) {
            assertTrue("timed out waiting for $what", System.currentTimeMillis() < until)
            idle()
            Thread.sleep(20)
        }
    }

    private fun choose(mode: AddToQueue) {
        c.settings.setAddToQueue(mode)
        runBlocking { withTimeout(10_000) { c.settings.flow.first { it.behavior.addToQueue == mode } } }
    }

    private fun clearQueueState() {
        c.queue.source.value = QueueSource(QueueKind.OTHER, "")
        c.queue.autoplayStart.value = -1
        c.queue.userQueued.value = emptySet()
        c.queue.smartShuffle.value = false
        c.queue.smartPicks.value = emptySet()
    }

    @Before fun setUp() {
        runBlocking { c.settings.editNow { it.clear() } }
        java.io.File(app.filesDir, "queue.json").delete()
        java.io.File(app.filesDir, "queue-place.json").delete()
        clearQueueState()
    }

    @After fun tearDown() {
        service?.let { runCatching { it.destroy() } }
        service = null
        PlaybackServices.running = null
        c.player.testPlayer = null
        own?.release()
        clearQueueState()
        java.io.File(app.filesDir, "queue.json").delete()
        java.io.File(app.filesDir, "queue-place.json").delete()
        runBlocking { c.settings.editNow { it.clear() } }
        idle()
    }

    private fun order(p: ExoPlayer): List<Int> {
        val t = p.currentTimeline
        val out = ArrayList<Int>()
        var i = t.getFirstWindowIndex(p.shuffleModeEnabled)
        while (i != C.INDEX_UNSET && out.size < t.windowCount) {
            out += i
            i = t.getNextWindowIndex(i, Player.REPEAT_MODE_OFF, p.shuffleModeEnabled)
        }
        return out
    }

    private fun ahead(p: ExoPlayer) = order(p).let { o -> o.drop(o.indexOf(p.currentMediaItemIndex) + 1) }

    /** The queue's three headings, as PlayerQueue works them out. */
    private fun sections(p: ExoPlayer): Triple<List<String>, List<String>, List<String>> {
        val coming = ahead(p)
        val from = c.queue.autoplayStart.value.let { if (it > 0) it else p.mediaItemCount }
        val s = QueueEdit.sections(coming, p.queuedTest(c.queue.userQueued.value, coming)) { it >= from }
        fun ids(l: List<Int>) = l.map { p.getMediaItemAt(it).mediaId }
        return Triple(ids(s.queued), ids(s.upcoming), ids(s.autoplay))
    }

    /** A queue of [songs] with Autoplay's [auto] after them, on [p], the song at [current] playing. */
    private fun fill(p: ExoPlayer, source: QueueSource, songs: List<Song>, current: Int) {
        c.queue.source.value = source
        c.queue.autoplayStart.value = songs.size
        p.setMediaItems((songs + auto).map { it.toMediaItem() }, current, 0)
        idle()
    }

    private val playlist = QueueSource(QueueKind.PLAYLIST, "A playlist")
    private val single = QueueSource(QueueKind.SINGLE, "Autoplay", seedId = "list0")

    /** The plain run of adds, in every state the report could have been in: this part was right already. */
    @Test fun sevenAddsOneAfterAnotherStayInOrder() {
        for (mode in AddToQueue.entries) for (shuffle in listOf(false, true)) for (repeat in listOf(Player.REPEAT_MODE_OFF, Player.REPEAT_MODE_ALL, Player.REPEAT_MODE_ONE)) {
            for ((source, songs, current) in listOf(Triple(playlist, list, 0), Triple(playlist, list, 3), Triple(single, list.take(1), 0), Triple(single, list.take(1), 2))) {
                val case = "$mode shuffle=$shuffle repeat=$repeat ${source.kind} current=$current"
                choose(mode)
                clearQueueState()
                own?.release()
                val p = ExoPlayer.Builder(app).build().also { own = it }
                p.setShuffleOrder(HistoryShuffleOrder(IntArray(0)) { p.currentMediaItemIndex })
                c.player.testPlayer = p
                fill(p, source, songs, current)
                if (shuffle) {
                    // The listener's list shuffled, Autoplay's still after it.
                    val n = songs.size
                    val first = (0 until n).filter { it != current }.shuffled(kotlin.random.Random(7))
                    val order = if (current < n) listOf(current) + first + (n until p.mediaItemCount) else (0 until p.mediaItemCount).toList()
                    p.setShuffleOrder(HistoryShuffleOrder(order.toIntArray()) { p.currentMediaItemIndex })
                    p.shuffleModeEnabled = true
                }
                p.repeatMode = repeat
                added.forEach { c.player.addToQueue(it) }
                val ids = order(p).map { p.getMediaItemAt(it).mediaId }
                assertEquals("$case: as added", added.map { it.id }, ids.filter { it.startsWith("add") })
                assertTrue("$case: all the listener's", c.queue.userQueued.value.containsAll(added.map { it.id }))
                // Autoplay's boundary still has Autoplay's songs behind it.
                val from = c.queue.autoplayStart.value
                val behind = (from until p.mediaItemCount).map { p.getMediaItemAt(it).mediaId }
                assertEquals("$case: Autoplay's", auto.map { it.id }.filter { id -> behind.contains(id) }, behind.filter { !it.startsWith("add") })
                if (mode == AddToQueue.NEXT_IN_ORDER) assertEquals("$case: next in queue", added.map { it.id }, sections(p).first)
            }
        }
    }

    private fun startService(): PlaybackService {
        val s = Robolectric.buildService(PlaybackService::class.java).create()
        service = s
        idle()
        return s.get()
    }

    /**
     * "Songs, not videos": a queued music video coming up next is swapped for its song, which has another id. It stopped
     * counting as added, and the five added after it went down with it: the next add landed in front of them all.
     */
    @Test fun aQueuedVideoSwappedForItsSongStaysQueued() {
        choose(AddToQueue.NEXT_IN_ORDER)
        val video = Song("videoId0001", "A video", isVideo = true, durationSec = 200)
        val song = Song("songId00001", "A video", durationSec = 200)
        c.plays.learn(video.id, song, PairSource.VIDEO_MATCH)
        // Online, as far as Prism can tell: offline it keeps the video unless the song is on the phone.
        @Suppress("UNCHECKED_CAST")
        val online = c.network.javaClass.getDeclaredField("_online").apply { isAccessible = true }.get(c.network) as kotlinx.coroutines.flow.MutableStateFlow<Boolean>
        online.value = true
        val p = startService().player
        // One song played, now on in Autoplay's.
        fill(p, single, list.take(1), 1)
        c.player.addToQueue(video)
        added.take(5).forEach { c.player.addToQueue(it) }
        waitFor("the video's song in its place") { (0 until p.mediaItemCount).any { p.getMediaItemAt(it).mediaId == song.id } }
        c.player.addToQueue(added[5])
        val (queued, upcoming, _) = sections(p)
        assertEquals(listOf(song.id) + added.take(6).map { it.id }, queued)
        assertEquals(emptyList<String>(), upcoming)
    }

    /**
     * Prism closed by the phone and opened again: queue.json held the songs only, so the added ones and Autoplay's all
     * came back as "Next from Autoplay", above a second "Autoplay", and the next add went in front of them.
     */
    @Test fun aRestartKeepsWhatWasAddedAndWhereAutoplayBegins() {
        choose(AddToQueue.NEXT_IN_ORDER)
        val first = startService()
        fill(first.player, single, list.take(1), 0)
        added.take(6).forEach { c.player.addToQueue(it) }
        val before = sections(first.player)
        assertEquals(added.take(6).map { it.id }, before.first)
        service!!.destroy()
        service = null
        PlaybackServices.running = null
        idle()
        // A new process knows nothing of the queue.
        clearQueueState()
        val p = startService().player
        assertEquals(before, sections(p))
        c.player.addToQueue(added[6])
        assertEquals(added.map { it.id }, sections(p).first)
        assertEquals(auto.map { it.id }, sections(p).third)
    }

    /**
     * The list's copy of a song playing, an added copy of it later in shuffle order but earlier in item order: restoring
     * looked for it before shuffle was back, so it left "Next in queue" with the songs added after it.
     */
    @Test fun aRestartWithShuffleKeepsAnAddedCopyThatComesLaterOnlyInShuffleOrder() {
        choose(AddToQueue.NEXT_IN_ORDER)
        // Items: the added copy of list1, an added song, then the list's list0 and list1 (playing).
        val saved = SavedQueue(
            listOf(list[1], added[0], list[0], list[1]), index = 3, positionMs = 0, title = "A playlist",
            shuffle = true, shuffleOrder = listOf(3, 0, 1, 2), marked = listOf(0, 1), queued = listOf(list[1].id, added[0].id),
        )
        java.io.File(app.filesDir, "queue.json").writeText(com.prism.music.data.innertube.InnerTube.json.encodeToString(SavedQueue.serializer(), saved))
        val p = startService().player
        assertEquals(3, p.currentMediaItemIndex)
        assertEquals(listOf(list[1].id, added[0].id), sections(p).first)
    }

    private fun item(id: String) = MediaItem.Builder().setMediaId(id).build()

    /** A queue started from the car or by voice forgets the old one's added songs, as one started on the phone does. */
    @Test fun aQueueStartedByTheCarOrVoiceForgetsTheOldOnesAddedSongs() {
        val s = startService()
        val controller = MediaSession.ControllerInfo.createTestOnlyControllerInfo("com.example.car", 1, 1, 0, 0, false, Bundle.EMPTY, true)
        val session = s.onGetSession(controller)!!
        val callback = Class.forName(PlaybackService::class.java.name + "\$LibraryCallback")
            .getDeclaredConstructor(PlaybackService::class.java).apply { isAccessible = true }
            .newInstance(s) as MediaLibraryService.MediaLibrarySession.Callback
        // What the car has browsed, so nothing is asked of YouTube.
        val tree = (PlaybackService::class.java.getDeclaredField("tree\$delegate").apply { isAccessible = true }.get(s) as Lazy<*>).value as MediaTree
        @Suppress("UNCHECKED_CAST")
        fun map(name: String) = MediaTree::class.java.getDeclaredField(name).apply { isAccessible = true }.get(tree) as MutableMap<String, Any>
        map("folders")["mine"] = "Mine" to list
        map("songs")[added[0].id] = added[0]
        c.library.toggleLike(auto[0])
        waitFor("the liked song") { c.library.likedShown.value.isNotEmpty() }

        val spoken = MediaItem.Builder().setRequestMetadata(MediaItem.RequestMetadata.Builder().setSearchQuery("liked songs").build()).build()
        val starts = mapOf(
            "Shuffle play" to listOf(item(MediaTree.SHUFFLE + "mine")),
            "DJ set" to listOf(item(MediaTree.DJ + "mine")),
            "a song in a list" to listOf(item(list[2].id)),
            "a single song" to listOf(item(added[0].id)),
            "several songs" to list.map { it.toMediaItem() },
            "voice" to listOf(spoken),
        )
        // Every one of them is checked, so a failure names each start that kept the old queue's.
        val kept = starts.mapNotNull { (what, items) ->
            c.queue.autoplayStart.value = 2
            c.queue.userQueued.value = setOf(list[1].id)
            val started = callback.onSetMediaItems(session, controller, items, 0, 0)
            waitFor(what) { started.isDone }
            assertTrue("$what: songs", started.get().mediaItems.isNotEmpty())
            what.takeIf { c.queue.userQueued.value.isNotEmpty() || c.queue.autoplayStart.value != -1 }
        }
        assertEquals(emptyList<String>(), kept)
    }

    /** A list started as the service comes up keeps its own bookkeeping, not the saved queue's. */
    @Test fun aQueueAlreadyStartedIsNotGivenTheSavedOnesAutoplay() {
        choose(AddToQueue.NEXT_IN_ORDER)
        val first = startService()
        fill(first.player, single, list.take(1), 0)
        c.player.addToQueue(added[0])
        service!!.destroy()
        service = null
        PlaybackServices.running = null
        idle()
        clearQueueState()
        // As [PlayerConnection.playQueue] leaves it before the player is there.
        c.queue.source.value = playlist
        startService()
        assertEquals(-1, c.queue.autoplayStart.value)
        assertEquals(emptySet<String>(), c.queue.userQueued.value)
    }

    /** Smart Shuffle counted the added songs as the list's own and put a pick among them, cutting "Next in queue". */
    @Test fun smartShufflesPicksStayOutOfNextInQueue() {
        choose(AddToQueue.NEXT_IN_ORDER)
        val s = startService()
        val p = s.player
        val songs = (0 until 10).map { Song("own$it", "Own $it") }
        c.queue.source.value = playlist
        p.setMediaItems(songs.map { it.toMediaItem() }, 0, 0)
        p.setShuffleOrder(HistoryShuffleOrder(IntArray(songs.size) { it }) { p.currentMediaItemIndex })
        p.shuffleModeEnabled = true
        idle()
        added.take(6).forEach { c.player.addToQueue(it) }
        // Recommendations ready, so none are asked of YouTube.
        fun field(name: String) = PlaybackService::class.java.getDeclaredField(name).apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        (field("smartPool").get(s) as ArrayDeque<Song>).addAll((0 until 4).map { Song("pick$it", "Pick $it") })
        field("smartPoolFor").set(s, c.queue.source.value)
        c.queue.smartShuffle.value = true
        PlaybackService::class.java.getDeclaredMethod("smartAhead").apply { isAccessible = true }.invoke(s)
        waitFor("a pick in the queue") { (0 until p.mediaItemCount).any { p.getMediaItemAt(it).mediaId.startsWith("pick") } }
        idle()
        assertEquals(added.take(6).map { it.id }, sections(p).first)
    }

    /** An item queue.json can't keep moves the marks and Autoplay's start up with the songs after it. */
    @Test fun aSongLeftOutOfTheSaveMovesTheMarksWithIt() {
        val json = com.prism.music.data.innertube.InnerTube.json
        val songs = listOf(list[0], null, added[0], auto[0]).map { s -> s?.let { json.encodeToString(Song.serializer(), it) } }
        val text = savedQueueText(songs, 0, 0, "Mix", false, emptyList(), Player.REPEAT_MODE_OFF, autoplayStart = 3, marked = setOf(2), queued = listOf("add0"))
        val saved = json.decodeFromString(SavedQueue.serializer(), text)
        assertEquals(2, saved.autoplayStart)
        assertEquals(listOf(1), saved.marked)
        assertEquals(listOf("add0"), saved.queued)
    }
}
