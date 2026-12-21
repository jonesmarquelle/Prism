package com.prism.music

import android.content.Context
import com.prism.music.data.Backup
import com.prism.music.data.BackupPart
import com.prism.music.data.db.LyricsDao
import com.prism.music.data.db.LyricsEntity
import com.prism.music.data.innertube.InnerTube
import com.prism.music.data.innertube.YouTubeMusic
import com.prism.music.data.lyrics.LyricsRepository
import com.prism.music.data.lyrics.LyricsSyncSession
import com.prism.music.data.lyrics.UserLyricsStore
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.LyricsPrefs
import com.prism.music.data.prefs.LyricsSource
import com.prism.music.data.prefs.MenuAction
import com.prism.music.data.prefs.MenuGroup
import com.prism.music.ui.player.menuIcon
import com.prism.music.ui.player.menuLabel
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * 1.8.9 (S1) Backup & menu integration: user-synced lyrics export and restore cleanly with [Backup],
 * survive unrelated partial restores, and win first in [LyricsRepository] after restore.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class LyricsSyncBackupTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val files get() = app.filesDir
    private val data get() = files.parentFile!!
    private var prevResources: android.content.res.Resources? = null

    @Before fun setUp() {
        prevResources = Strings.resources
        Strings.resources = app.resources
        cleanUpFiles()
    }

    @After fun tearDown() {
        cleanUpFiles()
        Strings.resources = prevResources
    }

    private fun cleanUpFiles() {
        File(files, UserLyricsStore.DIR).deleteRecursively()
        File(files, "restore_pending").deleteRecursively()
        File(data, "shared_prefs/lyrics_choice.xml").delete()
        app.getSharedPreferences("lyrics_choice", Context.MODE_PRIVATE).edit().clear().commit()
    }

    private fun fakeDao(rows: List<LyricsEntity> = emptyList()): LyricsDao {
        val map = LinkedHashMap<String, LyricsEntity>().apply {
            rows.forEach { put("${it.songId}|${it.source}", it) }
        }
        return object : LyricsDao {
            override suspend fun get(songId: String, source: String) = map["$songId|$source"]
            override suspend fun put(e: LyricsEntity) { map["${e.songId}|${e.source}"] = e }
            override suspend fun clearMisses() {}
            override suspend fun allFor(songId: String) = map.values.filter { it.songId == songId && it.content.isNotEmpty() }
        }
    }

    @Test fun userLyricsBelongsToHistoryBackupPart() {
        assertEquals(BackupPart.HISTORY, Backup.filePart(UserLyricsStore.DIR))
        val store = UserLyricsStore(File(files, UserLyricsStore.DIR))
        store.put("songA", "[00:01.00]Hello")

        val historyFiles = Backup.filesToBackUp(data, files, setOf(BackupPart.HISTORY))
            .map { it.relativeTo(data).invariantSeparatorsPath }
        assertTrue("HISTORY includes synced.json: $historyFiles", "files/${UserLyricsStore.DIR}/${UserLyricsStore.FILE_NAME}" in historyFiles)

        for (other in listOf(BackupPart.SETTINGS, BackupPart.LIBRARY, BackupPart.ACCOUNTS, BackupPart.DOWNLOADS)) {
            val taken = Backup.filesToBackUp(data, files, setOf(other))
                .map { it.relativeTo(data).invariantSeparatorsPath }
            assertFalse("$other must not include user_lyrics: $taken", taken.any { it.startsWith("files/${UserLyricsStore.DIR}/") })
        }
    }

    @Test fun userSyncedLyricsRoundTripThroughBackupExportAndRestore() = runBlocking {
        val ytSong = Song("ytBackup123", "Backup Song", listOf(ArtistRef("Artist")), durationSec = 200)
        val localSong = Song("local:777", "Local Backup", listOf(ArtistRef("Local Artist")), durationSec = 150)
        val ytLrc = LyricsSyncSession.fromPlainText("Line one\nLine two").tap(1_200L).tap(4_800L).toLrc()
        val localLrc = LyricsSyncSession.fromPlainText("Local one").tap(3_000L).toLrc()

        val settings = AppSettings(lyrics = LyricsPrefs(order = listOf(LyricsSource.LRCLIB)))
        val http = OkHttpClient()
        val choices = app.getSharedPreferences("lyrics_choice", Context.MODE_PRIVATE)
        val store = UserLyricsStore(File(files, UserLyricsStore.DIR))
        val repoBefore = LyricsRepository(http, fakeDao(), YouTubeMusic(InnerTube(http, { settings })), { settings }).apply {
            this.choices = choices.asStore()
            this.userLyrics = store
        }
        assertNotNull(repoBefore.saveUserLyrics(ytSong, ytLrc))
        assertNotNull(repoBefore.saveUserLyrics(localSong, localLrc))
        choices.edit().commit()

        // Export HISTORY files into a zip archive in Backup's exact format.
        val zipBytes = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { zip ->
                zip.putNextEntry(ZipEntry("prism-backup.json"))
                zip.write("""{"format":2,"app":"${app.packageName}","parts":["HISTORY"]}""".toByteArray())
                zip.closeEntry()
                Backup.filesToBackUp(data, files, setOf(BackupPart.HISTORY)).forEach { f ->
                    zip.putNextEntry(ZipEntry(f.relativeTo(data).invariantSeparatorsPath))
                    f.inputStream().use { it.copyTo(zip) }
                    zip.closeEntry()
                }
            }
        }.toByteArray()

        // Wipe device's user_lyrics and choices (simulating a fresh install / wipe before restore).
        File(files, UserLyricsStore.DIR).deleteRecursively()
        store.reload()
        assertNull(store.get(ytSong.id))
        assertNull(store.get(localSong.id))

        // Unpack zip into restore_pending (as Backup.restore does) and applyPending (as PrismApp.onCreate does).
        val staging = File(files, "restore_pending").apply { mkdirs() }
        ZipInputStream(zipBytes.inputStream()).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                if (e.isDirectory) continue
                val target = File(staging, e.name)
                target.parentFile?.mkdirs()
                target.outputStream().use { zip.copyTo(it) }
            }
        }
        Backup.applyPending(app)

        // Fresh UserLyricsStore + LyricsRepository (even with competing cached LRCLIB lyrics) loads user-synced first.
        val restoredStore = UserLyricsStore(File(files, UserLyricsStore.DIR))
        val competing = listOf(
            LyricsEntity(ytSong.id, LyricsSource.LRCLIB.name, true, "[00:00.50]Online copy", 2_000_000_000_000L),
        )
        val repoAfter = LyricsRepository(http, fakeDao(competing), YouTubeMusic(InnerTube(http, { settings })), { settings }).apply {
            this.userLyrics = restoredStore
        }

        val ytRestored = repoAfter.auto(ytSong)
        assertNotNull(ytRestored)
        assertEquals(LyricsSource.USER, ytRestored!!.source)
        assertEquals(listOf(1_200L, 4_800L), ytRestored.lines.filter { !it.isGap }.map { it.timeMs })
        assertEquals(listOf("Line one", "Line two"), ytRestored.lines.filter { !it.isGap }.map { it.text })

        val localRestored = repoAfter.auto(localSong)
        assertNotNull(localRestored)
        assertEquals(LyricsSource.USER, localRestored!!.source)
        assertEquals(listOf(3_000L), localRestored.lines.filter { !it.isGap }.map { it.timeMs })
    }

    @Test fun restoringSettingsOrLibraryAloneKeepsUserSyncedLyrics() {
        val store = UserLyricsStore(File(files, UserLyricsStore.DIR))
        store.put("keepMe", "[00:02.00]Still here")

        fun stage(part: String) {
            val staging = File(files, "restore_pending").apply { deleteRecursively(); mkdirs() }
            File(staging, "prism-backup.json").writeText("""{"format":2,"app":"${app.packageName}","parts":["$part"]}""")
        }

        stage("SETTINGS")
        Backup.applyPending(app)
        store.reload()
        assertEquals("[00:02.00]Still here", store.get("keepMe"))

        stage("LIBRARY")
        Backup.applyPending(app)
        store.reload()
        assertEquals("[00:02.00]Still here", store.get("keepMe"))
    }

    @Test fun syncMenuActionLivesInLyricsGroup() {
        assertEquals(MenuGroup.LYRICS, MenuAction.SYNC_LYRICS.group)
        assertEquals("Sync these lyrics", menuLabel(MenuAction.SYNC_LYRICS))
        assertNotNull(menuIcon(MenuAction.SYNC_LYRICS))
    }
}
