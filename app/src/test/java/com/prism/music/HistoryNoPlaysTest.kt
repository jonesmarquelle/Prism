package com.prism.music

import android.content.Context
import androidx.room.Room
import com.prism.music.data.db.PlayEventEntity
import com.prism.music.data.db.PrismDatabase
import com.prism.music.data.db.toEntity
import com.prism.music.data.imports.HistoryImporter
import com.prism.music.data.imports.ImportPreview
import com.prism.music.data.imports.ImportSource
import com.prism.music.data.imports.LiveGuard
import com.prism.music.data.imports.ParsedPlay
import com.prism.music.data.imports.TakeoutHistory
import com.prism.music.data.imports.YouTubeLive
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import com.prism.music.ui.screens.broughtMessage
import com.prism.music.ui.screens.pickedMessage
import com.prism.music.ui.screens.settings.youTubeLiveRowValue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.time.Instant
import java.time.ZoneId

/**
 * A Reddit report on 1.8.8: "Count history from" said "YouTube Music (live): On. No plays yet" for days, and a Takeout
 * of watch-history.json brought nothing. Takeout heads some YouTube Music plays "YouTube" (their link is to
 * music.youtube.com); a history read with no music plays in it, or only Prism's own, says so; the live row says when it
 * last looked; and an account named first by its channel id, then by its email, is still the same account.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class HistoryNoPlaysTest {
    private val app = RuntimeEnvironment.getApplication()
    private val db = Room.inMemoryDatabaseBuilder(app, PrismDatabase::class.java).allowMainThreadQueries().build()
    private val prefs = app.getSharedPreferences(YouTubeLive.PREFS, Context.MODE_PRIVATE)

    @After fun close() { db.close(); prefs.edit().clear().commit() }

    private fun takeout(header: String, url: String) = Json.parseToJsonElement(
        """{"header":"$header","title":"Watched Song x","titleUrl":"$url","subtitles":[{"name":"Artist x - Topic"}],"time":"2026-11-20T10:00:00.000Z"}""",
    ).jsonObject

    // ---- Takeout

    @Test fun aYouTubeHeadedPlayOnMusicYouTubeComIsAPlay() {
        val p = TakeoutHistory.entry(takeout("YouTube", "https://music.youtube.com/watch?v=abcdefghijk"), null)
        assertNotNull("YouTube Music's play under a \"YouTube\" header", p)
        assertEquals("abcdefghijk", p!!.youtubeId)
        assertEquals("Song x", p.title)
        assertEquals("Artist x", p.artist)
        assertNotNull(TakeoutHistory.entry(takeout("YouTube Music", "https://music.youtube.com/watch?v=abcdefghijk"), null))
    }

    @Test fun aPlainYouTubeVideoIsStillLeftOut() {
        assertNull(TakeoutHistory.entry(takeout("YouTube", "https://www.youtube.com/watch?v=abcdefghijk"), null))
        assertNull(TakeoutHistory.entry(takeout("YouTube", "https://evil.example/?u=https://music.youtube.com/watch?v=abcdefghijk"), null))
    }

    @Test fun aHistoryWithNoMusicSaysHowManyEntriesItRead() {
        val json = """[
            {"header":"YouTube","title":"Watched A video","titleUrl":"https://www.youtube.com/watch?v=aaaaaaaaaaa","time":"2026-11-20T10:00:00Z"},
            {"header":"YouTube","title":"Watched Another","titleUrl":"https://www.youtube.com/watch?v=bbbbbbbbbbb","time":"2026-11-20T09:00:00Z"}
        ]"""
        var entries = 0
        val plays = ArrayList<ParsedPlay>()
        val found = TakeoutHistory.read("watch-history.json", ByteArrayInputStream(json.toByteArray()), onEntry = { entries++ }) { plays += it }
        assertTrue(found)
        assertEquals(2, entries)
        assertEquals(0, plays.size)
        val preview = ImportPreview(ImportSource.TAKEOUT, entries = 4_210)
        assertEquals("Your history was read (4,210 entries), but none of them were YouTube Music plays.", pickedMessage(preview))
        assertEquals(
            "Nothing Prism can bring was in it. Pick the zip as it came, or the JSON files in it.",
            pickedMessage(ImportPreview(ImportSource.TAKEOUT)),
        )
        assertNull("something to show: the preview", pickedMessage(ImportPreview(ImportSource.TAKEOUT, plays = 3, songs = 2, firstAt = 1, lastAt = 2)))
    }

    @Test fun playsThatWereAllPrismsOwnSaySo() = runBlocking {
        val at = Instant.parse("2026-11-20T10:00:00Z").toEpochMilli()
        db.songs().upsert(Song("x", "Song x", listOf(ArtistRef("Artist x")), durationSec = 200).toEntity())
        db.plays().insert(PlayEventEntity(songId = "x", timestamp = at + 200_000, playedMs = 200_000))
        val stats = HistoryImporter(db).session(ImportSource.TAKEOUT).apply {
            add(ParsedPlay(at, 200_000, "Song x", "Artist x", sourceId = "x", youtubeId = "x", estimated = true))
        }.finish()
        assertEquals(0, stats.stored)
        assertEquals(1, stats.prismsOwn)
        assertEquals(0, stats.alreadyThere)
        assertEquals("Nothing new: that play was one of Prism's own, already counted.", broughtMessage(stats))
        assertEquals(
            "Nothing new: those 12 plays were Prism's own, already counted.",
            broughtMessage(HistoryImporter.Stats(read = 12, stored = 0, alreadyThere = 0, prismsOwn = 12, songs = 3, newSongs = 0)),
        )
    }

    // ---- YouTube Music (live) in "Count history from"

    @Test fun theLiveRowSaysWhereItStands() {
        val now = Instant.parse("2026-11-23T12:00:00Z").toEpochMilli()
        val ok = LiveGuard.State.OK
        val checked = youTubeLiveRowValue(0, true, ok, now - 5 * 60_000L, now)
        assertTrue(checked, checked.startsWith("No plays from elsewhere yet · last checked "))
        val plays = youTubeLiveRowValue(1_204, true, ok, now - 5 * 60_000L, now)
        assertTrue(plays, plays.startsWith("1,204 plays · last checked "))
        assertEquals("On. It starts from your history as it is now", youTubeLiveRowValue(0, true, ok, null, now))
        assertEquals("Paused for a day: YouTube Music didn't answer", youTubeLiveRowValue(3, true, LiveGuard.State.PAUSED, now, now))
        assertEquals("YouTube Music didn't answer. Prism tries again later", youTubeLiveRowValue(0, true, LiveGuard.State.NOT_ANSWERING, now, now))
        assertEquals("off, with plays kept", "7 plays", youTubeLiveRowValue(7, false, ok, null, now))
    }

    // ---- An account named by its channel id, then by its email

    @Test fun anEmailArrivingIsNotANewAccount() = runBlocking {
        prefs.edit().putBoolean("on", true).commit()
        var page = listOf("a", "b", "c")
        var account = "0|UCchannel"
        var now = Instant.parse("2026-11-23T09:00:00Z").toEpochMilli()
        fun song(id: String) = Song(id, "Song $id", listOf(ArtistRef("Artist $id")), durationSec = 200)
        val live = YouTubeLive(
            prefs, db, HistoryImporter(db), read = { listOf("Today" to page.map(::song)) }, account = { account },
            jobs = object : YouTubeLive.Jobs { override fun schedule() {}; override fun cancel() {} },
            clock = { now }, zone = { ZoneId.of("UTC") },
        )
        assertEquals("the starting point", 0, live.sync())
        account = "0|a@b.com"
        now += 3_600_000L
        page = listOf("x", "a", "b", "c")
        assertEquals("the email loaded: the same account, x counts", 1, live.sync())
        // Two different emails, or two channel ids, are still two accounts.
        assertTrue(!YouTubeLive.sameAccount("0|a@b.com", "0|c@d.com"))
        assertTrue(!YouTubeLive.sameAccount("0|UCone", "0|UCtwo"))
    }
}
