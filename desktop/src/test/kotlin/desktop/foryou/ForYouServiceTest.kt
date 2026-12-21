package desktop.foryou

import com.prism.music.data.foryou.Exclusions
import com.prism.music.data.foryou.ForYou
import com.prism.music.data.foryou.RecFeedback
import com.prism.music.data.model.NextResult
import desktop.ui.debug.FakePlayer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Made for you and radio put together: a newer radio wins, and a phone's library brought in is followed. */
class ForYouServiceTest {
    private val kit = ForYouTestKit()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @After fun tearDown() { scope.cancel(); kit.close() }

    private fun forYou(k: ForYouTestKit = kit): ForYou {
        val ctx = k.context()
        return ForYou(k.db, { FakeSources() }, ctx, RecFeedback(ctx), Exclusions(ctx), now = { k.now }, zone = { k.zone })
    }

    /** #7: a radio asked for earlier, still waiting for YouTube, never replaces one asked for later. */
    @Test
    fun aNewerRadioWins() = runBlocking {
        val a = kit.song("a", "Band A")
        val b = kit.song("b", "Band B")
        val askedA = CompletableDeferred<Unit>()
        val gateA = CompletableDeferred<Unit>()
        val radio = RadioSource { videoId, _, _, _ ->
            if (videoId == "a") { askedA.complete(Unit); gateA.await() }
            NextResult((1..5).map { kit.song("$videoId-$it", "Band R$it") }, null, null, emptyMap())
        }
        val player = FakePlayer()
        val service = ForYouService(forYou(), null, radio, QueueEndRadio(player, { _, _, _, _ -> null }), scope)
        val first = scope.launch { service.startRadio(a) }
        askedA.await()
        assertTrue(service.startRadio(b))
        gateA.complete(Unit)
        withTimeout(5_000) { first.join() }
        assertEquals("b", player.state.value.queue.first().id)
    }

    /**
     * #9: a phone's library swapped in: Made for you is made again from it, and Prism's own radio reads the new history
     * (not what it read before).
     */
    @Test
    fun aLibraryBroughtInIsFollowed() = runBlocking {
        val f = forYou()
        val ctx = kit.context()
        val own = OwnRadio(kit.db, RecFeedback(ctx), Exclusions(ctx), now = { kit.now })
        val service = ForYouService(f, null, RadioSource { _, _, _, _ -> NextResult(emptyList(), null, null, emptyMap()) }, null, scope, ownRadio = own)
        f.refresh()
        assertEquals("nothing played here yet", emptyList<Any>(), f.mixes.value)

        // The phone's library: a week of plays, in a database of its own, closed.
        val phone = ForYouTestKit()
        try {
            val byArtist = phone.weekOfPlays()
            val seed = byArtist.getValue("Band A").first()
            assertEquals("Prism's own radio has nothing to go on yet", 0, own.picks(listOf(seed.id), emptySet(), 10).size)
            phone.db.close()
            service.followLibrary(kit.db)
            kit.db.replaceWith(File(phone.dir, "prism.db"), File(kit.dir, "kept"))
            withTimeout(60_000) { while (f.mixes.value.isNullOrEmpty()) delay(50) }
            assertTrue("Made for you from the phone's plays", f.mixes.value!!.any { it.id == "daily:1" })
            assertTrue("Prism's own radio reads the new history", own.picks(listOf(seed.id), emptySet(), 10).isNotEmpty())
        } finally {
            phone.close()
        }
    }
}
