package desktop.data.backup

import com.prism.music.data.db.PlayEventEntity
import com.prism.music.data.db.SongEntity
import desktop.data.DesktopDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Bringing a phone backup's library over, as the account page does it (made-up rows only, never a real backup). */
class LibraryImporterTest {
    @get:Rule val tmp = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @After fun stop() = scope.cancel()

    private fun importer(db: DesktopDatabase) =
        LibraryImporter(db, scope, workRoot = File(tmp.root, "work"), keepIn = File(tmp.root, "kept"))

    private fun settled(i: LibraryImporter): BringState = runBlocking {
        withTimeout(30_000) { i.state.first { it != BringState.Working && it != BringState.Idle } }
    }

    @Test
    fun aPhonesLibraryComesIntoAnEmptyComputer() {
        DesktopDatabase.open(File(tmp.newFolder("desktop"), "prism.db")).use { db ->
            val i = importer(db)
            i.start(TestBackups.backup(tmp, TestBackups.phoneDb(tmp)))
            val done = settled(i) as BringState.Done
            assertEquals(1, done.songs)
            assertEquals(2, done.plays)
            assertTrue(done.keptCopy.isFile)
            assertEquals("Made-up phone song", runBlocking { db.db.songs().get("p1") }?.title)
            i.dismiss()
            assertEquals(BringState.Idle, i.state.value)
        }
    }

    @Test
    fun aComputerWithItsOwnLibraryIsAskedFirst() {
        DesktopDatabase.open(File(tmp.newFolder("desktop"), "prism.db")).use { db ->
            runBlocking {
                db.db.songs().upsert(SongEntity("d1", "Made-up desktop song", "Desk", null, null, null, 100, null))
                db.db.plays().insert(PlayEventEntity(songId = "d1", timestamp = 1, playedMs = 20_000))
            }
            val i = importer(db)
            val file = TestBackups.backup(tmp, TestBackups.phoneDb(tmp))
            i.start(file)
            assertEquals(BringState.AskReplace(file), settled(i))
            // No: nothing changes.
            i.answerReplace(false)
            assertEquals(BringState.Idle, i.state.value)
            assertEquals("Made-up desktop song", runBlocking { db.db.songs().get("d1") }?.title)
            // Asked again, yes: the phone's library takes its place.
            i.start(file)
            settled(i)
            i.answerReplace(true)
            assertTrue(settled(i) is BringState.Done)
            assertNull(runBlocking { db.db.songs().get("d1") })
        }
    }

    @Test
    fun whatCantComeOverIsSaidInPlainWords() {
        DesktopDatabase.open(File(tmp.newFolder("desktop"), "prism.db")).use { db ->
            val i = importer(db)
            i.start(File(tmp.root, "notes.txt").apply { writeText("not a backup") })
            assertEquals(BringState.Failed("That file isn't a Prism backup"), settled(i))
            i.dismiss()
            i.start(TestBackups.backup(tmp, db = null))
            assertEquals(BringState.NoLibrary, settled(i))
        }
    }

    @Test
    fun screensFollowTheLibraryThatCameIn() = runBlocking {
        DesktopDatabase.open(File(tmp.newFolder("desktop"), "prism.db")).use { db ->
            val liked = db.live { it.songs().likedIdsFlow() }
            assertEquals(emptyList<String>(), withTimeout(10_000) { liked.first() })
            val i = importer(db)
            i.start(TestBackups.backup(tmp, TestBackups.phoneDb(tmp)))
            settled(i)
            // The same flow, read after the swap, is on the phone's library (the old one ended without failing).
            assertEquals(listOf("p1"), withTimeout(10_000) { liked.first { it.isNotEmpty() } })
        }
    }
}

/** Made-up phone backups for tests. */
object TestBackups {
    /** A phone database at this version with one liked song and two plays. */
    fun phoneDb(tmp: TemporaryFolder): File {
        val f = File(tmp.newFolder(), "prism.db")
        DesktopDatabase.open(f).use { d ->
            runBlocking {
                d.db.songs().upsert(SongEntity("p1", "Made-up phone song", "Phone Artist", "UCp", null, null, 210, null, liked = true, likedAt = 9, primaryArtist = "Phone Artist"))
                d.db.plays().insert(PlayEventEntity(songId = "p1", timestamp = 100, playedMs = 50_000, source = "album"))
                d.db.plays().insert(PlayEventEntity(songId = "p1", timestamp = 200, playedMs = 60_000))
            }
        }
        return f
    }

    /** A backup zip holding [db] as its database (none: made without "Listening history & Replay"). */
    fun backup(tmp: TemporaryFolder, db: File?): File {
        val parts = if (db != null) "\"SETTINGS\",\"HISTORY\"" else "\"SETTINGS\""
        val manifest = """{"format":2,"app":"com.prism.music","versionCode":72,"versionName":"1.8.9.5","createdAt":1,""" +
            """"withDownloads":false,"downloads":[],"parts":[$parts],"bring":false}"""
        val f = File(tmp.root, "backup-${System.nanoTime()}.zip")
        ZipOutputStream(f.outputStream()).use { z ->
            fun put(name: String, bytes: ByteArray) { z.putNextEntry(ZipEntry(name)); z.write(bytes); z.closeEntry() }
            put("prism-backup.json", manifest.toByteArray())
            put("settings.json", "{}".toByteArray())
            if (db != null) put("databases/prism.db", db.readBytes())
        }
        return f
    }
}
