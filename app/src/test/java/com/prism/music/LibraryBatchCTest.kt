package com.prism.music

import com.prism.music.data.PrismAccount
import com.prism.music.data.SongsFrom
import com.prism.music.data.friendlyMessage
import com.prism.music.data.innertube.YouTubeMusic
import com.prism.music.data.innertube.arr
import com.prism.music.data.innertube.str
import com.prism.music.data.model.CollectionKind
import com.prism.music.data.model.CollectionPage
import com.prism.music.data.model.Song
import com.prism.music.ui.screens.LiveCollection
import com.prism.music.ui.screens.removeSongsFromPlaylist
import com.prism.music.ui.screens.songsFromLabel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * 1.8.9 Batch C (Library) tests:
 * - I123: playlist removal survives page-scope cancellation; friendlyMessage never leaks CancellationException text.
 * - I63b (#646) + I100 (#672): Episodes for later ("SE") extracts setVideoIds, removes with or without slot, and moves.
 * - I104: long playlist continuations load automatically without scrolling (including retry and empty-chunk handling).
 * - I97 (#666): Songs "From" drops stale playlist ids so count is 0 when none are picked.
 * - I69 (#653): kept copies are shadowed while the original is in the account, and clearBroughtCopies removes them all.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class LibraryBatchCTest {

    // ---------------------------------------------------------------- I123

    @Test
    fun friendlyMessageNeverReturnsCancellationText() {
        val direct = CancellationException("rememberCoroutineScope left the composition")
        val wrapped = RuntimeException(direct)
        assertEquals("Try again.", direct.friendlyMessage("Try again."))
        assertEquals("Try again.", wrapped.friendlyMessage("Try again."))
        assertFalse(direct.friendlyMessage("Try again.").contains("composition", ignoreCase = true))
    }

    @Test
    fun removingSeveralSongsSurvivesPageScopeCancellation() = runBlocking {
        val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val pageScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val s1 = Song("aaaaaaaaaaa", "One")
            val s2 = Song("bbbbbbbbbbb", "Two")
            val s3 = Song("ccccccccccc", "Three")
            val songs = MutableStateFlow(listOf(s1, s2, s3))
            val slots = mapOf(s1.id to "set1", s2.id to "set2", s3.id to "set3")
            val removed = mutableListOf<Pair<String, String?>>()
            val gate = CompletableDeferred<Unit>()
            var result: Pair<Boolean, String?>? = null

            val job = removeSongsFromPlaylist(
                appScope = appScope,
                songs = songs,
                slots = slots,
                picked = listOf(s1, s2),
                remove = { vid, svid ->
                    if (vid == s1.id) gate.await()
                    removed += vid to svid
                },
                onDone = { ok, why -> result = ok to why },
            )
            // Cancel the page's composition scope mid-removal (like pressing Back or a reload).
            pageScope.cancel(CancellationException("rememberCoroutineScope left the composition"))
            gate.complete(Unit)
            job.join()

            assertEquals(listOf(s1.id to "set1", s2.id to "set2"), removed)
            assertEquals(listOf(s3), songs.value)
            assertEquals(true to null, result)
            assertFalse((result?.second ?: "").contains("left the composition", ignoreCase = true))
        } finally {
            appScope.cancel()
        }
    }

    // ---------------------------------------------------------------- I63b + I100

    @Test
    fun episodesForLaterReadsSetVideoIdsAndSupportsRemoveAndMove() = runBlocking {
        val epRow = { id: String, slot: String ->
            """{"musicMultiRowListItemRenderer":{
                "title":{"runs":[{"text":"Episode $id"}]},
                "onTap":{"watchEndpoint":{"videoId":"$id"}},
                "menu":{"menuRenderer":{"items":[
                    {"menuServiceItemRenderer":{"serviceEndpoint":{"playlistEditEndpoint":{
                        "playlistId":"SE",
                        "actions":[{"action":"ACTION_REMOVE_VIDEO","removedVideoId":"$id","setVideoId":"$slot"}]
                    }}}}
                ]}}
            }}"""
        }
        val sePage = """{"contents":{"x":{"musicResponsiveHeaderRenderer":{"title":{"runs":[{"text":"Episodes for later"}]}}},
            "y":{"musicShelfRenderer":{"contents":[${epRow("ep111111111", "slot1")},${epRow("ep222222222", "slot2")}]}}}}"""

        val yt = FakeYouTube(signedIn = true) { endpoint, body ->
            when (endpoint) {
                "browse" -> if (body.str("browseId") == "VLSE") 200 to sePage else 404 to "{}"
                "browse/edit_playlist" -> 200 to """{"status":"STATUS_SUCCEEDED"}"""
                else -> 404 to "{}"
            }
        }

        val page = yt.ytm.playlist("SE")
        assertEquals(listOf("ep111111111", "ep222222222"), page.songs.map { it.id })
        assertEquals(mapOf("ep111111111" to "slot1", "ep222222222" to "slot2"), page.setVideoIds)

        // Remove with slot uses ACTION_REMOVE_VIDEO.
        yt.ytm.removeFromPlaylist("SE", "ep111111111", "slot1")
        // Remove without slot falls back to ACTION_REMOVE_VIDEO_BY_VIDEO_ID.
        yt.ytm.removeFromPlaylist("SE", "ep222222222", null)
        // Rearrange uses ACTION_MOVE_VIDEO_BEFORE.
        yt.ytm.movePlaylistItem("SE", "slot2", "slot1")

        val edits = yt.sentTo("browse/edit_playlist")
        assertEquals(3, edits.size)
        assertEquals("ACTION_REMOVE_VIDEO", edits[0].arr("actions")?.firstOrNull().str("action"))
        assertEquals("slot1", edits[0].arr("actions")?.firstOrNull().str("setVideoId"))
        assertEquals("ACTION_REMOVE_VIDEO_BY_VIDEO_ID", edits[1].arr("actions")?.firstOrNull().str("action"))
        assertEquals("ep222222222", edits[1].arr("actions")?.firstOrNull().str("removedVideoId"))
        assertEquals("ACTION_MOVE_VIDEO_BEFORE", edits[2].arr("actions")?.firstOrNull().str("action"))
        assertEquals("slot2", edits[2].arr("actions")?.firstOrNull().str("setVideoId"))
        assertEquals("slot1", edits[2].arr("actions")?.firstOrNull().str("movedSetVideoIdSuccessor"))
    }

    // ---------------------------------------------------------------- I104

    @Test
    fun longPlaylistLoadsAllContinuationsAutomatically() = runBlocking {
        val page1 = """{"contents":{"x":{"musicResponsiveHeaderRenderer":{"title":{"runs":[{"text":"Big list"}]}}},
            "y":{"musicPlaylistShelfRenderer":{"contents":[${PlaylistEditsTest.row("s0000000001")},${PlaylistEditsTest.row("s0000000002")}]}},
            "z":{"continuationItemRenderer":{"continuationEndpoint":{"continuationCommand":{"token":"tok2"}}}}}}"""
        val page2 = """{"onResponseReceivedActions":[{"appendContinuationItemsAction":{"continuationItems":[
            ${PlaylistEditsTest.row("s0000000003")},${PlaylistEditsTest.row("s0000000004")},
            {"continuationItemRenderer":{"continuationEndpoint":{"continuationCommand":{"token":"tok3"}}}}
        ]}}]}"""
        val page3 = """{"continuationContents":{"musicShelfContinuation":{"contents":[
            ${PlaylistEditsTest.row("s0000000005")}
        ]}}}"""

        var tok2Calls = 0
        val yt = FakeYouTube { endpoint, body ->
            if (endpoint != "browse") return@FakeYouTube 404 to "{}"
            when {
                body.str("browseId") == "VLPLbig" -> 200 to page1
                body.str("continuation") == "tok2" -> {
                    tok2Calls++
                    // First attempt fails transiently; LiveCollection retries and loads all pages.
                    if (tok2Calls == 1) 500 to "{}" else 200 to page2
                }
                body.str("continuation") == "tok3" -> 200 to page3
                else -> 404 to "{}"
            }
        }

        val first = yt.ytm.playlist("PLbig")
        assertEquals("tok2", first.continuation)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val live = LiveCollection(first, scope, yt.ytm::playlistPage, retryDelayMs = 0L)
            live.loadingMore.first { !it }
            assertEquals(
                listOf("s0000000001", "s0000000002", "s0000000003", "s0000000004", "s0000000005"),
                live.songs.value.map { it.id },
            )
        } finally {
            scope.cancel()
        }
    }

    // ---------------------------------------------------------------- I97

    @Test
    fun songsFromDropsStalePlaylistIdsSoCountIsZeroWhenNonePicked() {
        val stale = SongsFrom(liked = true, playlists = listOf("PLgone1", "PLgone2", "PLgone3", "PLgone4"))
        val pruned = stale.onlyIn(setOf("VLPLreal1", "prism_1"))
        assertTrue(pruned.isDefault)
        assertEquals(0, pruned.playlists.size)
        assertEquals("Liked songs", songsFromLabel(pruned))

        // Matching works with or without VL prefix.
        val mixed = SongsFrom(liked = false, playlists = listOf("PLreal1", "PLgone1"))
        assertEquals(SongsFrom(liked = false, playlists = listOf("PLreal1")), mixed.onlyIn(setOf("VLPLreal1")))
        // If liked was false and all playlists vanished, falls back to Liked songs.
        assertEquals(SongsFrom(), SongsFrom(liked = false, playlists = listOf("PLgone1")).onlyIn(setOf("VLPLreal1")))
    }

    // ---------------------------------------------------------------- I69

    @Test
    fun keptCopiesAreShadowedWhileOriginalIsInAccountAndCanBeClearedInOneGo() {
        val brought = mapOf("VLPLone" to "prism_copy1", "PLtwo" to "prism_copy2")
        // Signed in with both originals in account: both copies shadowed.
        assertEquals(
            setOf("prism_copy1", "prism_copy2"),
            PrismAccount.shadowedCopies(brought, setOf("PLone", "VLPLtwo"), signedIn = true),
        )
        // Original PLtwo removed from account: only prism_copy1 shadowed, prism_copy2 shows up.
        assertEquals(
            setOf("prism_copy1"),
            PrismAccount.shadowedCopies(brought, setOf("PLone"), signedIn = true),
        )
        // Signed out: nothing shadowed.
        assertEquals(
            emptySet<String>(),
            PrismAccount.shadowedCopies(brought, setOf("PLone", "VLPLtwo"), signedIn = false),
        )

        // Part 2: clearBroughtCopies removes all brought copies and leaves the user's own Prism playlists.
        val made = lazy { AppContainer(RuntimeEnvironment.getApplication()) }
        val container = made.value
        try {
            container.account.create("Sam")
            val copy1 = container.prismLibrary.create("Copy 1")
            val copy2 = container.prismLibrary.create("Copy 2")
            val own = container.prismLibrary.create("My own list")
            // Simulate profile.brought pointing at copy1 & copy2.
            val dir = java.io.File(container.app.filesDir, "account")
            val file = java.io.File(dir, "profile.json")
            file.writeText("""{"name":"Sam","createdAt":1,"brought":{"PL1":"$copy1","PL2":"$copy2"},"broughtAt":100}""")
            container.account.reload()

            val removed = container.account.clearBroughtCopies()
            assertEquals(2, removed)
            assertEquals(listOf(own), container.prismLibrary.lists.value.map { it.id })
            assertTrue(container.account.profile.value?.brought.orEmpty().isEmpty())
            assertEquals(0L, container.account.profile.value?.broughtAt)
        } finally {
            made.closeAfterTest()
        }
    }
}
