package desktop.data.backup

import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.prism.music.data.db.PlayEventEntity
import com.prism.music.data.db.SongEntity
import com.prism.music.data.db.SongTagEntity
import com.prism.music.data.db.TransitionEntity
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.SettingsRepository
import desktop.data.DesktopDatabase
import desktop.data.DesktopPaths
import desktop.data.DesktopSettings
import desktop.data.TestDatabases
import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * Made-up desktop and phone data for the backup tests: no real account, cookie, token or lyric anywhere. The cookie
 * holds a made-up session pair so the sign-in's checks take it.
 */
internal object BackupKit {
    const val COOKIE = "SAPISID=made-up-sapisid-4711; SID=made-up-sid"
    const val COOKIE_MARK = "made-up-sapisid-4711"

    /** A new, empty data folder under the test data folder (never the real one). */
    fun newDataDir(name: String): File = Files.createTempDirectory(DesktopPaths.dataDir.toPath(), "$name-").toFile()

    /** Settings with a few of the listener's choices and a made-up sign-in (held in memory, as SignInStore puts it). */
    fun settingsWithChoices(dir: File): SettingsRepository = DesktopSettings.open(dir).also { s ->
        runBlocking {
            s.editNow { p ->
                p[stringPreferencesKey("made_up_choice")] = "violet"
                p[booleanPreferencesKey("made_up_switch")] = true
                p[intPreferencesKey("made_up_count")] = 7
                p[floatPreferencesKey("made_up_level")] = 0.25f
                p[stringSetPreferencesKey("made_up_pins")] = setOf("a", "b")
                p[booleanPreferencesKey("desktop_keep_playing_in_tray")] = true
                p[stringPreferencesKey("cookie")] = COOKIE
                p[stringPreferencesKey("account_name")] = "Made-up Listener"
                p[intPreferencesKey("auth_user")] = 0
            }
        }
    }

    fun song(id: String, title: String, liked: Boolean = false) = SongEntity(
        id = id, title = title, artistName = "Made-up Artist", artistId = null, albumTitle = null, albumId = null,
        durationSec = 180, thumbnail = null, liked = liked, likedAt = if (liked) 100 else 0, lastPlayed = 50, primaryArtist = "Made-up Artist",
    )

    /** A desktop database with songs, a like, plays, a tag and a transition. */
    fun fillDatabase(db: DesktopDatabase, tag: String = "Gym") {
        db.write { r ->
            r.songs().upsertAll(listOf(song("aaaaaaaaaaa", "Made-up Song One", liked = true), song("bbbbbbbbbbb", "Made-up Song Two")))
            r.plays().insert(PlayEventEntity(songId = "aaaaaaaaaaa", timestamp = 1_000, playedMs = 60_000))
            r.plays().insert(PlayEventEntity(songId = "bbbbbbbbbbb", timestamp = 2_000, playedMs = 90_000))
            r.backup().putTags(listOf(SongTagEntity(tag, "aaaaaaaaaaa", 10)))
            r.backup().putTransitions(listOf(TransitionEntity("PLmadeup", "aaaaaaaaaaa", "bbbbbbbbbbb", 1000, 2000, 3000, "blend", false, 5)))
        }
    }

    /** The desktop's own files and preference files, and what a phone backup left for the phone. */
    fun fillFiles(dir: File) {
        fun put(rel: String, text: String) = File(dir, rel).also { it.parentFile.mkdirs(); it.writeText(text) }
        put("prefs/for_you_feedback.json", """{"state":"{\"less\":[\"made-up\"]}"}""")
        put("prefs/exclusions.json", """{"artists":"[]","songs":"[{\"id\":\"ccccccccccc\",\"name\":\"Made-up\"}]"}""")
        put("prefs/discover.json", """{"week_x":"2026-50"}""")
        put("looks/looks.json", """{"basis":"made-up-look","seasons_ended":"[\"winter-2025\"]"}""")
        put("looks/icon_style.json", """{"pack":"PRISM","rounded":"false","like_star":"true"}""")
        File(dir, "backdrops").mkdirs(); File(dir, "backdrops/photo-1.jpg").writeBytes(byteArrayOf(1, 2, 3, 4))
        put("headphone_eq.json", """{"made-up device":"made-up headphones"}""")
        put("loudness.properties", "aaaaaaaaaaa=-9.5\n")
        put("phone/shared_prefs/artist_prefs.xml", "<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<map>\n    <string name=\"favorites\">[]</string>\n</map>\n")
        put("phone/files/library/prism.json", """{"playlists":[{"id":"made-up","name":"Made-up list"}]}""")
        put("phone/files/rewind/2025.json", """{"made":"up"}""")
    }

    /** Every file under [dir] by its path, with its bytes (folders and the given [skip] paths left out). */
    fun snapshotFiles(dir: File, skip: (String) -> Boolean = { false }): Map<String, List<Byte>> =
        dir.walkTopDown().filter { it.isFile }.map { it.relativeTo(dir).invariantSeparatorsPath to it }
            .filter { (rel, _) -> !skip(rel) }.associate { (rel, f) -> rel to f.readBytes().toList() }

    /** A zip's entries by name with their bytes ([skip] names left out). */
    fun entries(zip: File, skip: (String) -> Boolean = { false }): Map<String, List<Byte>> = ZipFile(zip).use { z ->
        z.entries().asSequence().filter { !it.isDirectory && !skip(it.name) }.associate { e -> e.name to z.getInputStream(e).readBytes().toList() }
    }

    /** What a database holds that a backup carries: songs, plays, tags, transitions (each sorted). */
    fun contents(file: File): List<List<String>> = TestDatabases.peek(file) {
        fun q(sql: String) = prepare(sql).use { st ->
            buildList { while (st.step()) add((0 until st.getColumnCount()).joinToString("|") { i -> if (st.isNull(i)) "null" else st.getText(i) }) }
        }
        listOf(
            q("SELECT id, title, artistName, liked, likedAt FROM songs ORDER BY id"),
            q("SELECT songId, timestamp, playedMs FROM play_events ORDER BY timestamp"),
            q("SELECT tag, songId, addedAt FROM song_tags ORDER BY tag, songId"),
            q("SELECT playlistId, fromId, toId, outMs, inMs, lengthMs, style, snap, changedAt FROM transitions ORDER BY playlistId"),
        )
    }

    fun zip(to: File, vararg entries: Pair<String, ByteArray>, stored: Set<String> = emptySet()): File {
        ZipOutputStream(to.outputStream()).use { z ->
            for ((name, bytes) in entries) {
                val e = ZipEntry(name)
                if (name in stored) {
                    e.method = ZipEntry.STORED
                    e.size = bytes.size.toLong()
                    e.crc = java.util.zip.CRC32().also { it.update(bytes) }.value
                }
                z.putNextEntry(e); z.write(bytes); z.closeEntry()
            }
        }
        return to
    }

    /**
     * A phone's backup, made with made-up data the way the phone's data/Backup.kt writes one (its writer needs Android,
     * so it can't run here): manifest, tagged settings with a sign-in, the phone's own database (its exported schema),
     * the library's tags, the phone's preference files as Android writes them, and files of every kind, including ones
     * a computer never takes (downloads, the Last.fm connection, the old settings store).
     */
    fun phoneBackup(to: File, work: File, parts: String = "\"SETTINGS\",\"LIBRARY\",\"HISTORY\",\"ACCOUNTS\",\"DOWNLOADS\""): File {
        val db = TestDatabases.phoneBuilt(File(work, "phone-db/prism.db"))
        val c = androidx.sqlite.driver.bundled.BundledSQLiteDriver().open(db.absolutePath)
        try {
            c.prepare(TestDatabases.songSql("ddddddddddd", "Made-up Phone Song")).use { it.step() }
            c.prepare("INSERT INTO song_tags (tag, songId, addedAt) VALUES ('Phone tag', 'ddddddddddd', 3)").use { it.step() }
        } finally { c.close() }
        val tags = TagsFile(listOf(TagEntry("Phone tag", listOf(TaggedSong(Song("ddddddddddd", "Made-up Phone Song", listOf(ArtistRef("Made-up Artist"))), 3)))))
        val settings = """{"made_up_choice":"s:teal","made_up_switch":"b:false","made_up_count":"i:3","made_up_pins":"S:[\"x\"]",""" +
            """"cookie":"s:$COOKIE","account_name":"s:Made-up Phone Listener","auth_user":"i:0"}"""
        val xml = { body: String -> "<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<map>\n$body</map>\n" }
        return zip(
            to,
            "prism-backup.json" to """{"format":2,"app":"com.prism.music","versionCode":72,"versionName":"1.8.9.5","createdAt":1,"withDownloads":true,"downloads":[],"parts":[$parts]}""".toByteArray(),
            "settings.json" to settings.toByteArray(),
            "databases/prism.db" to db.readBytes(),
            "files/library/tags.json" to BackupLibrary.tagsJson(tags).toByteArray(),
            "files/library/transitions.json" to """{"rows":[]}""".toByteArray(),
            "files/library/prism.json" to """{"playlists":[{"id":"phone-made-up","name":"Phone list"}]}""".toByteArray(),
            "files/rewind/2025.json" to """{"phone":"made-up"}""".toByteArray(),
            "files/downloads/ddddddddddd.m4a" to ByteArray(64) { 7 },
            "files/account/prism-account.json" to """{"secret":"made-up-account-secret"}""".toByteArray(),
            "files/datastore/prism_settings.preferences_pb" to byteArrayOf(9, 9, 9),
            "shared_prefs/exclusions.xml" to xml("    <string name=\"artists\">[{&quot;id&quot;:&quot;UCmadeup&quot;,&quot;name&quot;:&quot;Made &amp; Up&quot;}]</string>\n").toByteArray(),
            "shared_prefs/looks.xml" to xml("    <string name=\"basis\">phone-look</string>\n    <set name=\"seasons_ended\">\n        <string>winter-2025</string>\n    </set>\n").toByteArray(),
            "shared_prefs/icon_style.xml" to xml("    <string name=\"pack\">CLASSIC</string>\n    <boolean name=\"like_star\" value=\"true\" />\n").toByteArray(),
            "shared_prefs/artist_prefs.xml" to xml("    <string name=\"favorites\">[{&quot;id&quot;:&quot;UCmadeup&quot;}]</string>\n    <long name=\"saved_at\" value=\"12345\" />\n").toByteArray(),
            "shared_prefs/lastfm.xml" to xml("    <string name=\"session\">made-up-lastfm-session</string>\n").toByteArray(),
            "shared_prefs/discord.xml" to xml("    <string name=\"token\">made-up-discord-token</string>\n").toByteArray(),
            "shared_prefs/download_skips.xml" to xml("    <string name=\"x\">y</string>\n").toByteArray(),
        )
    }

    /** Stages [zip] for [dir] and puts it in place, as the next start would. */
    fun restore(zip: File, dir: File): PendingRestore.Result {
        BackupRestore.stage(zip, dir)
        return PendingRestore.apply(dir)
    }

    val ALL = setOf(BackupPart.SETTINGS, BackupPart.LIBRARY, BackupPart.HISTORY, BackupPart.ACCOUNTS)
}
