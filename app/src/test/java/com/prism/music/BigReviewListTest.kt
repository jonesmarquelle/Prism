package com.prism.music

import androidx.room.Room
import com.prism.music.data.db.ImportMatchEntity
import com.prism.music.data.db.PrismDatabase
import com.prism.music.data.imports.HistoryImporter
import com.prism.music.data.imports.MatchStatus
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * 1.8.9.5 (#743): "Needs a look" with 2,500 waiting songs, three 2 KB candidates each (about 15 MB of candidate text).
 * The list took every column of every row in one cursor and closed the app ("Couldn't read row 591 ... CursorWindow");
 * now the list takes only what its rows show, each row reads its own candidates, and "Take the best match for all"
 * goes a page of 200 at a time.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class BigReviewListTest {
    private val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), PrismDatabase::class.java).allowMainThreadQueries().build()
    private val importer = HistoryImporter(db)

    @After fun close() = db.close()

    private fun song(id: String, i: Int) = Song(id, "Song $i ".padEnd(2_000, 'x'), listOf(ArtistRef("Artist $i", null)), null, 200)

    private fun fill(rows: Int) = runBlocking {
        val list = (0 until rows).map { i ->
            ImportMatchEntity(
                songKey = "key%05d".format(i), title = "Song $i", artist = "Artist $i", status = MatchStatus.REVIEW.name,
                candidates = HistoryImporter.candidatesJson((0 until 3).map { k -> song("c$i-$k", i) }),
            )
        }
        list.chunked(100).forEach { db.imports().putMatches(it) }
    }

    @Test fun theListOpensAndEachRowReadsItsOwnCandidates() = runBlocking {
        fill(2_500)
        val rows = db.imports().reviewRowsFlow().first()
        assertEquals(2_500, rows.size)
        assertEquals(2_500, db.imports().reviewWithCandidatesFlow().first())
        val last = rows.last()
        assertEquals(3, HistoryImporter.candidatesOf(db.imports().candidatesOf(last.songKey)).size)
    }

    @Test fun takeTheBestForAllFinishesInPagesOfTwoHundred() = runBlocking {
        fill(2_500)
        // One waiting song with nothing to take: it stays, and doesn't stop the pages.
        db.imports().putMatches(listOf(ImportMatchEntity("a-nothing", "Lost", "Nobody", status = MatchStatus.REVIEW.name)))
        assertEquals(2_500, importer.takeBestPaged())
        assertEquals(listOf("a-nothing"), db.imports().reviewRowsFlow().first().map { it.songKey })
        assertEquals(MatchStatus.FIXED.name, db.imports().match("key02499")!!.status)
        assertEquals("c2499-0", db.imports().match("key02499")!!.matchedId)
        assertTrue(HistoryImporter.PAGE == 200)
    }
}
