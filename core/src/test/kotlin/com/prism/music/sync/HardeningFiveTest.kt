package com.prism.music.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The fifth read's findings on e56e1458 (fix round 5). */
class HardeningFiveTest {
    private val w = World()
    private val phone = Device("phone", w)
    private val pc = Device("pc", w)
    private val playlist = SyncKinds.PLAYLIST

    private fun reason(block: () -> Unit): SyncRefusedException.Reason? =
        try { block(); null } catch (e: SyncRefusedException) { e.reason }

    // ---------------------------------------------------------------- B1. Paging under a retired id finishes

    @Test fun pagesUnderARetiredIdFinish() {
        // The PC holds 5 changes made under "old"; the phone has retired "old".
        val hp = pc.store.hello("x")
        val under = (1..5).map { Change(it.toLong(), playlist, "o$it", Stamp(w.t, it, "old"), "\"$it\"") }
        pc.engine.receive(SyncBatch("old", under, mapOf("old" to 5L), answers = hp.fingerprint()), "x")
        val h = phone.store.hello("x")
        phone.engine.receive(SyncBatch("new", listOf(Change(1, SyncStore.RETIRED, "old", Stamp(w.t, 0, "new"), "1")), emptyMap(), answers = h.fingerprint()), "x")
        assertTrue("old" in phone.store.retired())
        // The phone fetches what the PC holds under "old" again, one change a page. (A hello without the peer's key,
        // which never read this exchange's progress back and resent the first change on every page, no longer compiles.)
        var pages = 0
        do {
            val b = pc.engine.answer(phone.engine.hello("pc"), "phone", maxChanges = 1)
            phone.engine.receive(b, "pc")
            pages++
        } while (b.more && pages < 50)
        assertTrue("$pages pages", pages <= 6)
        for (i in 1..5) assertEquals("\"$i\"", phone.playlists.rows["o$i"])
    }

    // ---------------------------------------------------------------- Held items say why, as a type

    @Test fun heldItemsSayWhyAsAType() {
        val small = Device("small", w, limits = SyncLimits(maxStoreBytes = 300_000))
        small.playlists.rejects += "refused"
        small.edit {
            playlists.rows["a"] = "\"" + "x".repeat(200_000) + "\""
        }
        small.edit {
            playlists.rows["full"] = "\"" + "x".repeat(200_000) + "\""         // the store would go over its cap
            playlists.rows["huge"] = "\"" + "x".repeat(SyncStore.MAX_VALUE) + "\"" // over this build's limits
        }
        val h = small.store.hello("newer")
        val fromNewer = Change(1, playlist, "l".repeat(SyncStore.MAX_ID + 1), Stamp(w.t, 0, "newer"), "1")
        val refused = Change(2, playlist, "refused", Stamp(w.t, 0, "newer"), "1")
        small.engine.receive(SyncBatch("newer", listOf(fromNewer, refused), mapOf("newer" to 2L), answers = h.fingerprint()), "newer")
        val held = small.engine.heldItems()
        assertEquals(HeldReason.STORE_FULL, held[ItemKey(playlist, "full")]?.reason)
        assertEquals(HeldReason.TOO_BIG_TO_SYNC, held[ItemKey(playlist, "huge")]?.reason)
        assertEquals(HeldReason.TOO_BIG_FOR_THIS_BUILD, held[ItemKey(playlist, fromNewer.id)]?.reason)
        assertEquals(HeldReason.APP_REFUSED, held[ItemKey(playlist, "refused")]?.reason)
        // The messages are as before.
        val text = small.engine.quarantinedItems()
        assertTrue(text[ItemKey(playlist, "full")]!!.contains("full"))
        assertTrue(text[ItemKey(playlist, fromNewer.id)]!!.contains("too big for this build"))
        assertEquals(held.mapValues { it.value.message }, text)
        assertEquals(setOf(playlist), small.engine.quarantined().map { it.kind }.toSet())
    }

    // ---------------------------------------------------------------- B2. Only this protocol; a newer one says so

    @Test fun aNewerProtocolIsRefusedWithItsOwnReason() {
        pc.edit { playlists.rows["p"] = "1" }
        val page = pc.engine.answer(phone.engine.hello("pc"), peerKey = "phone").copy(protocol = SyncHello.PROTOCOL + 1)
        assertEquals(SyncRefusedException.Reason.NEWER_PROTOCOL, reason { phone.engine.receive(page, "pc") })
        assertTrue("p" !in phone.playlists.rows)
    }

    @Test fun anOlderProtocolIsRefused() {
        pc.edit { playlists.rows["p"] = "1" }
        val page = pc.engine.answer(phone.engine.hello("pc"), peerKey = "phone").copy(protocol = SyncHello.PROTOCOL - 1)
        assertEquals("the sender runs an older Prism", SyncRefusedException.Reason.OLDER_PROTOCOL, reason { phone.engine.receive(page, "pc") })
        // And a hello of an older protocol gets an empty answer.
        assertTrue(pc.engine.answer(phone.engine.hello("pc").copy(protocol = SyncHello.PROTOCOL - 1), peerKey = "phone").changes.isEmpty())
    }
}
