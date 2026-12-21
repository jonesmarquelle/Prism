package desktop.data.extras

import android.content.FilePrefs
import com.prism.music.data.SongVersions
import com.prism.music.data.innertube.SongFacts
import com.prism.music.data.lyrics.LyricLine
import com.prism.music.data.model.AlbumItem
import com.prism.music.data.model.AlbumRef
import com.prism.music.data.model.ArtistItem
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.PlaylistItem
import com.prism.music.data.model.Song
import com.prism.music.data.model.SongItem
import desktop.data.backup.AndroidPrefs
import desktop.data.backup.DesktopParts
import desktop.data.backup.BackupPart
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Fake YouTube answers for the song extras: canned credits, facts and search results, counted. */
class FakeExtrasSource(
    val creditsById: Map<String, List<Pair<String, List<String>>>> = emptyMap(),
    val found: List<Song> = emptyList(),
    val facts: SongFacts = SongFacts(),
) : ExtrasSource {
    val asked = mutableListOf<String>()
    override suspend fun credits(songId: String) = creditsById[songId].orEmpty().also { asked += "credits:$songId" }
    override suspend fun facts(songId: String) = facts.also { asked += "facts:$songId" }
    override suspend fun search(query: String) = found.also { asked += "search:$query" }
}

/** Made-up songs for the extras' tests. */
object ExtrasKit {
    fun song(id: String, title: String = "Paper Lanterns", artist: String = "Lumen Bay", album: String? = "Made-up Tides", albumId: String? = "MPRE$id",
             sec: Int = 214, video: Boolean = false, thumb: String? = "https://lh3.googleusercontent.com/$id=w544-h544") =
        Song(id, title, listOf(ArtistRef(artist, "UC$artist")), album?.let { AlbumRef(it, albumId) }, sec, thumb, isVideo = video)

    /** A picture file [w]×[h] (PNG), made with Skia. */
    fun picture(dir: File, w: Int, h: Int, name: String = "pick.png"): File {
        val surface = org.jetbrains.skia.Surface.makeRasterN32Premul(w, h)
        surface.canvas.clear(0xFF3366CC.toInt())
        val bytes = surface.makeImageSnapshot().encodeToData(org.jetbrains.skia.EncodedImageFormat.PNG)!!.bytes
        return File(dir, name).apply { writeBytes(bytes) }
    }

    fun extras(dir: File, source: ExtrasSource = FakeExtrasSource(), plays: Int = 0, replayed: MutableList<String> = mutableListOf()) = SongExtras(
        OwnCovers(File(dir, "covers")),
        SongVersions(FilePrefs(File(dir, "prefs/song_versions.json"))),
        OwnBestParts(FilePrefs(File(dir, "prefs/best_part_mine.json"))),
        source, plays = { plays }, replay = { replayed += it },
    )
}

/** B12's data: own covers and photos, own best parts, versions, credits and what goes in a backup. */
class SongExtrasDataTest {
    @get:Rule val tmp = TemporaryFolder()

    @After fun clearShared() {
        OwnCovers.shared = null
        SongVersions.shared = null
    }

    @Test fun aPhotoIsKeptAsAScaledSquareJpeg() {
        val covers = OwnCovers(File(tmp.root, "covers"))
        val wide = ExtrasKit.picture(tmp.root, 2000, 1500)
        assertTrue(covers.usePhoto(OwnCovers.songKey("s1"), wide))
        val shown = covers.custom(OwnCovers.songKey("s1"))!!
        assertTrue(shown.startsWith("file:"))
        val file = File(shown.removePrefix("file:"))
        val bytes = file.readBytes()
        // A JPEG, cut to a square no bigger than 1200 px.
        assertEquals(0xFF.toByte(), bytes[0]); assertEquals(0xD8.toByte(), bytes[1])
        val image = org.jetbrains.skia.Image.makeFromEncoded(bytes)
        assertEquals(OwnCovers.MAX_PX, image.width)
        assertEquals(OwnCovers.MAX_PX, image.height)
        // A small picture isn't blown up.
        assertEquals(300, org.jetbrains.skia.Image.makeFromEncoded(Pictures.squareJpeg(ExtrasKit.picture(tmp.root, 300, 500, "s.png").readBytes(), 1200)!!).width)
        // Not a picture: refused, nothing kept.
        val text = File(tmp.root, "notes.txt").apply { writeText("not a picture") }
        assertFalse(covers.usePhoto(OwnCovers.albumKey("a1"), text))
        assertNull(covers.custom(OwnCovers.albumKey("a1")))
    }

    @Test fun picksSurviveARestartAndResetDeletesOurFile() {
        val dir = File(tmp.root, "covers")
        val covers = OwnCovers(dir)
        covers.usePhoto(OwnCovers.artistKey("UC1"), ExtrasKit.picture(tmp.root, 800, 800))
        covers.useImage(OwnCovers.albumKey("MP1"), "https://lh3.googleusercontent.com/other=w544")
        val photo = File(covers.custom(OwnCovers.artistKey("UC1"))!!.removePrefix("file:"))
        assertTrue(photo.isFile)
        // Kept by file name: a restore into another data folder finds it there.
        assertTrue(File(dir, "covers.json").readText().contains("own:"))
        val again = OwnCovers(dir)
        assertEquals(photo.absolutePath, again.custom(OwnCovers.artistKey("UC1"))!!.removePrefix("file:"))
        assertEquals("https://lh3.googleusercontent.com/other=w544", again.albumArt("MP1", null))
        // A new photo replaces the old one's file; Use the original removes it.
        again.usePhoto(OwnCovers.artistKey("UC1"), ExtrasKit.picture(tmp.root, 900, 600, "b.png"))
        assertFalse(photo.isFile)
        val second = File(again.custom(OwnCovers.artistKey("UC1"))!!.removePrefix("file:"))
        again.reset(OwnCovers.artistKey("UC1"))
        assertFalse(second.isFile)
        assertNull(OwnCovers(dir).custom(OwnCovers.artistKey("UC1")))
    }

    @Test fun aSongShowsItsOwnPickThenItsAlbumsThenItsVersionsThenItsOwn() {
        val ex = ExtrasKit.extras(tmp.root)
        val song = ExtrasKit.song("s1", albumId = "MP1")
        assertEquals(song.thumbnail, ex.covers.art(song))
        val version = ExtrasKit.song("v1", thumb = "https://lh3.googleusercontent.com/version=w544")
        ex.versions.set(song.id, SongVersions.Pick(version.id, "label", version))
        assertEquals(version.thumbnail, ex.covers.art(song))
        ex.covers.useImage(OwnCovers.albumKey("MP1"), "https://example.com/album.jpg")
        assertEquals("https://example.com/album.jpg", ex.covers.art(song))
        ex.covers.useImage(OwnCovers.songKey("s1"), "https://example.com/song.jpg")
        assertEquals("https://example.com/song.jpg", ex.covers.art(song))
        // Everything that draws a song without the extras at hand reads the same.
        assertEquals("https://example.com/song.jpg", song.art)
        assertEquals("https://example.com/song.jpg", OwnCovers.itemArt(SongItem(song)))
        // Pages' items: an album's, an artist's own photo, a playlist's.
        ex.covers.useImage(OwnCovers.artistKey("UC9"), "https://example.com/me.jpg")
        ex.covers.useImage("PL1", "https://example.com/pl.jpg")
        assertEquals("https://example.com/album.jpg", OwnCovers.itemArt(AlbumItem("MP1", "Made-up Tides", "Album", "https://x/own.jpg")))
        assertEquals("https://example.com/me.jpg", OwnCovers.itemArt(ArtistItem("UC9", "Lumen Bay", "", "https://x/a.jpg")))
        assertEquals("https://example.com/pl.jpg", OwnCovers.itemArt(PlaylistItem("PL1", "Night drive", "", "https://x/p.jpg")))
        assertEquals("https://x/q.jpg", OwnCovers.itemArt(PlaylistItem("PL2", "Other", "", "https://x/q.jpg")))
    }

    @Test fun ownBestPartsWinOverTheChorusAndPersist() {
        val file = File(tmp.root, "prefs/best_part_mine.json")
        val parts = OwnBestParts(FilePrefs(file))
        val lines = listOf(
            LyricLine(0, "Made-up opening line"), LyricLine(20_000, "Paper lanterns over the water"), LyricLine(40_000, "A made-up verse"),
            LyricLine(60_000, "Paper lanterns over the water"), LyricLine(80_000, "Another made-up verse"), LyricLine(100_000, "Paper lanterns over the water"),
        )
        val found = parts.startMs("s1", lines, 200_000)
        assertNotNull(found)
        parts.set("s1", 73_500)
        assertEquals(73_500L, parts.startMs("s1", lines, 200_000))
        assertEquals(73_500L, OwnBestParts(FilePrefs(file)).mine("s1"))
        parts.set("s1", null)
        assertEquals(found, parts.startMs("s1", lines, 200_000))
        assertNull(OwnBestParts(FilePrefs(file)).mine("s1"))
        // Never before the song's start.
        parts.set("s2", -5)
        assertEquals(0L, parts.mine("s2"))
    }

    @Test fun creditsFallBackToTheSameSongWhenThisUploadHasNone() = runBlocking {
        val song = ExtrasKit.song("video1", video = true)
        val twin = ExtrasKit.song("song1")
        val source = FakeExtrasSource(
            creditsById = mapOf("song1" to listOf("Performed by" to listOf("Lumen Bay"), "Written by" to listOf("A. Made-up"))),
            found = listOf(ExtrasKit.song("other", title = "Something else"), twin),
        )
        val ex = ExtrasKit.extras(tmp.root, source)
        assertEquals(listOf("Performed by" to listOf("Lumen Bay"), "Written by" to listOf("A. Made-up")), ex.credits(song))
        // With credits of its own, no search.
        val own = FakeExtrasSource(creditsById = mapOf("song1" to listOf("Produced by" to listOf("B. Made-up"))))
        assertEquals("Produced by", ExtrasKit.extras(File(tmp.root, "b"), own).credits(twin).single().first)
        assertTrue(own.asked.none { it.startsWith("search:") })
    }

    @Test fun versionsAreTheSameTitleAndAPickPlaysAndPersists() = runBlocking {
        val song = ExtrasKit.song("s1")
        val found = listOf(
            ExtrasKit.song("s1"), ExtrasKit.song("live", title = "Paper Lanterns (Live)", artist = "Lumen Bay"),
            ExtrasKit.song("cover", title = "Paper Lanterns", artist = "Someone Else", album = "Covers"), ExtrasKit.song("nope", title = "Harbor Lights"),
        )
        val replayed = mutableListOf<String>()
        val ex = ExtrasKit.extras(tmp.root, FakeExtrasSource(found = found), replayed = replayed)
        val versions = ex.otherVersions(song)
        assertEquals(listOf("live", "cover"), versions.map { it.id })
        // Nothing found anywhere: "couldn't look".
        assertTrue(runCatching { ExtrasKit.extras(File(tmp.root, "x")).otherVersions(song) }.isFailure)

        ex.pickVersion(song, SongVersions.Pick("live", SongExtras.versionLabel(versions[0]), versions[0]))
        assertEquals("live", ex.versions.streamedOf("s1"))
        assertEquals(listOf("s1"), replayed)
        // The pick is read again at the next start (the phone's song_versions file, same format).
        val again = SongVersions(FilePrefs(File(tmp.root, "prefs/song_versions.json")))
        assertEquals("live", again.of("s1"))
        assertEquals("Paper Lanterns (Live)", again.shown(song).title)
        // Facts are asked of the recording that plays.
        ex.facts(song)
        assertTrue((ex.source as FakeExtrasSource).asked.contains("facts:live"))
        // Original again.
        ex.pickVersion(song, null)
        assertNull(ex.versions.of("s1"))
        assertEquals(listOf("s1", "s1"), replayed)
    }

    @Test fun otherCoversAreOtherRecordingsOfTheTitle() = runBlocking {
        val song = ExtrasKit.song("s1")
        val found = listOf(
            ExtrasKit.song("a", thumb = "https://lh3.googleusercontent.com/A=w120"), ExtrasKit.song("b", thumb = "https://lh3.googleusercontent.com/A=w544"),
            ExtrasKit.song("c", thumb = "https://lh3.googleusercontent.com/C=w120"), ExtrasKit.song("v", video = true, thumb = "https://i.ytimg.com/vi/v/hq.jpg"),
            ExtrasKit.song("d", title = "Harbor Lights", thumb = "https://lh3.googleusercontent.com/D=w120"),
        )
        val covers = ExtrasKit.extras(tmp.root, FakeExtrasSource(found = found)).otherCovers(song)
        assertEquals(listOf("https://lh3.googleusercontent.com/A=w120", "https://lh3.googleusercontent.com/C=w120"), covers)
    }

    @Test fun picksBestPartsAndCoversGoInBackups() {
        assertEquals("prefs", DesktopParts.PREFS_HOME["song_versions"])
        assertEquals("prefs", DesktopParts.PREFS_HOME["best_part_mine"])
        assertEquals(BackupPart.LIBRARY, DesktopParts.OWN["covers"])
        // The phone reads its own best parts as numbers: every key of the file goes out as a long.
        val out = AndroidPrefs.fromDesktop(mapOf("s1" to "73500", "s2" to "x"), DesktopParts.PHONE_KINDS.getValue("best_part_mine"))
        assertEquals(AndroidPrefs.Kind.LONG, out.getValue("s1").kind)
        assertFalse("s2" in out)
        // A picked version's text goes out as it is.
        assertEquals(AndroidPrefs.Kind.STRING, AndroidPrefs.fromDesktop(mapOf("s1" to "v1\tlabel"), DesktopParts.PHONE_KINDS.getValue("song_versions")).getValue("s1").kind)
    }

    @Test fun pathTraversalAndOversizedPhotosAreRejected() {
        val outside = ExtrasKit.picture(tmp.root, 64, 64, "secret.png")
        val dir = File(tmp.root, "covers").apply { mkdirs() }
        // Tampered covers.json pointing outside the covers directory must never resolve or delete outside files.
        FilePrefs(File(dir, "covers.json")).edit().putString(OwnCovers.songKey("escape"), "own:../secret.png").apply()
        val covers = OwnCovers(dir)
        assertNull(covers.custom(OwnCovers.songKey("escape")))
        covers.reset(OwnCovers.songKey("escape"))
        assertTrue("outside file must not be deleted", outside.isFile)

        // Oversized file (> MAX_INPUT_BYTES) is rejected before reading into memory.
        val huge = File(tmp.root, "huge.png")
        java.io.RandomAccessFile(huge, "rw").use { it.setLength(OwnCovers.MAX_INPUT_BYTES + 1L) }
        assertFalse(covers.usePhoto(OwnCovers.songKey("huge"), huge))
        assertNull(covers.custom(OwnCovers.songKey("huge")))

        // Missing file / directory is rejected cleanly.
        assertFalse(covers.usePhoto(OwnCovers.songKey("dir"), dir))
    }

    @Test fun replayIfCurrentPassesExpectedSongId() {
        val reloaded = mutableListOf<String?>()
        val playing = ExtrasKit.song("s1")
        val player = object : desktop.player.PlayerController {
            override val state = kotlinx.coroutines.flow.MutableStateFlow(desktop.player.PlayerState(queue = listOf(playing), index = 0))
            override fun playQueue(songs: List<Song>, startIndex: Int, startMs: Long) {}
            override fun playNext(songs: List<Song>) {}
            override fun addToQueue(songs: List<Song>) {}
            override fun removeAt(index: Int) {}
            override fun move(from: Int, to: Int) {}
            override fun skipTo(index: Int) {}
            override fun play() {}
            override fun pause() {}
            override fun next() {}
            override fun previous() {}
            override fun seekTo(ms: Long) {}
            override fun setVolume(volume: Float) {}
            override fun setShuffle(on: Boolean) {}
            override fun setRepeat(mode: desktop.player.RepeatMode) {}
            override fun positionNow(): Long = 0L
            override fun reloadCurrent(expectedSongId: String?) { reloaded += expectedSongId }
        }
        SongExtrasSetup.replayIfCurrent(player, "other")
        assertTrue(reloaded.isEmpty())
        SongExtrasSetup.replayIfCurrent(player, "s1")
        assertEquals(listOf("s1"), reloaded)
    }
}
