package desktop.data.backup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/** The desktop's copy of the phone's part table, and the phone's preference files read and written. */
class BackupPartsTest {
    /**
     * The phone's PREFS_PARTS and FILE_PARTS (app/.../data/Backup.kt), read from its source: each name with its part.
     * Constants are looked up in the files they come from.
     */
    private fun phoneTable(block: String): Map<String, BackupPart?> {
        val src = File("../app/src/main/java/com/prism/music/data/Backup.kt").readText().replace("\r\n", "\n")
        val start = src.indexOf("private val $block")
        val end = src.indexOf("\n        }\n", start)
        val text = src.substring(start, end).lines().filterNot { it.trim().startsWith("//") }.joinToString("\n")
        val consts = mapOf(
            "com.prism.music.data.foryou.Discover.PREFS" to "discover",
            "com.prism.music.data.imports.YouTubeLive.PREFS" to "youtube_live",
            "com.prism.music.AppContainer.DOWNLOAD_SOUNDS" to "download_sound_from",
            "com.prism.music.AppContainer.SYNC_ADDRESSES" to "sync_link_addresses",
            "com.prism.music.data.stream.WayMemory.PREFS" to "stream_ways",
            "com.prism.music.data.spotify.SpotifyStore.PREFS" to "spotify",
            "com.prism.music.data.spotify.SpotifyStore.AUTH_PREFS" to "spotify_auth",
            "RestoredInstall.PREFS" to "install",
            "com.prism.music.ui.support.SupportMarks.PREFS" to "support",
            "com.prism.music.data.lyrics.UserLyricsStore.DIR" to "user_lyrics",
            "com.prism.music.data.spotify.Spotify.DIR" to "spotify",
            "com.prism.music.data.meta.PlaysAs.DIR" to "plays_as",
            "STAGING" to "restore_pending", "REDOWNLOAD" to "restore_downloads.json", "RESTORED_SETTINGS" to "restore_settings.json",
            "STORE_DIR" to "datastore", "SYNC_DIR" to "sync",
        )
        fun name(token: String): String {
            val t = token.trim()
            return if (t.startsWith("\"")) t.trim('"') else consts[t] ?: error("unknown constant $t in the phone's $block")
        }
        fun part(token: String): BackupPart? = token.trim().let { if (it == "null") null else BackupPart.valueOf(it.removePrefix("BackupPart.")) }
        val out = LinkedHashMap<String, BackupPart?>()
        Regex("""listOf\(([^)]*)\)\s*\.forEach\s*\{\s*put\(it,\s*([\w.]+)\)\s*\}""").findAll(text).forEach { m ->
            m.groupValues[1].split(',').map { it.trim() }.filter { it.isNotEmpty() }.forEach { out[name(it)] = part(m.groupValues[2]) }
        }
        Regex("""(?m)^\s*put\(([^,()]+),\s*([\w.]+)\)""").findAll(text).forEach { m -> out[name(m.groupValues[1])] = part(m.groupValues[2]) }
        return out
    }

    @Test fun thePartsAreThePhones() {
        // The phone's own source files the constants come from still say so.
        val app = File("../app/src/main/java/com/prism/music")
        assertTrue(File(app, "data/foryou/Discover.kt").readText().contains("const val PREFS = \"discover\""))
        assertTrue(File(app, "data/imports/YouTubeLive.kt").readText().contains("const val PREFS = \"youtube_live\""))
        assertTrue(File(app, "data/spotify/SpotifyStore.kt").readText().contains("const val AUTH_PREFS = \"spotify_auth\""))
        assertTrue(File(app, "AppContainer.kt").readText().contains("const val SYNC_ADDRESSES = \"sync_link_addresses\""))
        // LyricsSync.kt is :core's since the move (core/src/main/kotlin).
        assertTrue(File("../core/src/main/kotlin/com/prism/music/data/lyrics/LyricsSync.kt").readText().contains("const val DIR = \"user_lyrics\""))

        val prefs = phoneTable("PREFS_PARTS")
        val files = phoneTable("FILE_PARTS")
        assertTrue(prefs.size > 50)
        assertEquals(prefs, PhoneParts.PREFS)
        assertEquals(files, PhoneParts.FILES)
    }

    @Test fun eachEntryFindsItsPart() {
        assertEquals(BackupPart.LIBRARY, PhoneParts.partOf("shared_prefs/artist_prefs.xml"))
        assertEquals(BackupPart.HISTORY, PhoneParts.partOf("files/rewind/2025.json"))
        assertEquals(BackupPart.ACCOUNTS, PhoneParts.partOf("shared_prefs/lastfm.xml"))
        assertEquals(BackupPart.SETTINGS, PhoneParts.partOf("shared_prefs/something_new.xml"))
        assertEquals(null, PhoneParts.partOf("shared_prefs/discord.xml"))
        assertEquals(null, PhoneParts.partOf("files/datastore/prism_settings.preferences_pb"))
        // Every desktop preference file it keeps itself has the part its phone file has.
        DesktopParts.PREFS_HOME.keys.forEach { assertTrue(it, PhoneParts.prefsPart(it) != null) }
    }

    @Test fun onlyPlainPathsAreTaken() {
        val all = BackupKit.ALL
        assertTrue(BackupRestore.takes("files/library/prism.json", all))
        for (bad in listOf("../x", "files/../../x", "/files/x", "files\\x", "C:/x", "files//x", "files/./x", "files/x.", "shared_prefs/a/b.xml")) {
            assertFalse(bad, BackupRestore.takes(bad, all))
        }
        assertFalse(BackupRestore.takes("files/downloads/a.m4a", all + BackupPart.DOWNLOADS))
        assertFalse(BackupRestore.takes("shared_prefs/lastfm.xml", all))
        assertFalse(BackupRestore.takes("files/library/prism.json", all - BackupPart.LIBRARY))
        assertTrue(BackupRestore.takes("desktop/prefs/exclusions.json", all))
        assertFalse(BackupRestore.takes("desktop/prefs/exclusions.json", all - BackupPart.HISTORY))
        assertTrue(BackupRestore.takes("desktop/backdrops/photo.jpg", all))
        assertFalse(BackupRestore.takes("desktop/somewhere/else.txt", all))
    }

    @Test fun phonePreferenceFilesReadAndWrite() {
        val xml = """<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<map>
    <string name="text">a &amp; &lt;b&gt; &quot;c&quot;</string>
    <string name="empty"></string>
    <boolean name="on" value="true" />
    <int name="count" value="-3" />
    <long name="at" value="1700000000000" />
    <float name="level" value="0.5" />
    <set name="ids">
        <string>x</string>
        <string>y</string>
    </set>
    <null name="gone" />
</map>
"""
        val v = AndroidPrefs.read(xml.byteInputStream())
        assertEquals(AndroidPrefs.Value(AndroidPrefs.Kind.STRING, "a & <b> \"c\""), v["text"])
        assertEquals(AndroidPrefs.Value(AndroidPrefs.Kind.STRING, ""), v["empty"])
        assertEquals(AndroidPrefs.Value(AndroidPrefs.Kind.BOOLEAN, "true"), v["on"])
        assertEquals(AndroidPrefs.Value(AndroidPrefs.Kind.INT, "-3"), v["count"])
        assertEquals(AndroidPrefs.Value(AndroidPrefs.Kind.LONG, "1700000000000"), v["at"])
        assertEquals(AndroidPrefs.Value(AndroidPrefs.Kind.FLOAT, "0.5"), v["level"])
        assertEquals(AndroidPrefs.Value(AndroidPrefs.Kind.SET, set = listOf("x", "y")), v["ids"])
        assertFalse(v.containsKey("gone"))
        // Written and read back: the same values with the same kinds.
        assertEquals(v, AndroidPrefs.read(AndroidPrefs.write(v).byteInputStream()))
        // The desktop's text and back, with the kinds the phone reads.
        val desktop = AndroidPrefs.toDesktop(v)
        assertEquals("[\"x\",\"y\"]", desktop["ids"])
        val kinds = mapOf("on" to AndroidPrefs.Kind.BOOLEAN, "count" to AndroidPrefs.Kind.INT, "at" to AndroidPrefs.Kind.LONG,
            "level" to AndroidPrefs.Kind.FLOAT, "ids" to AndroidPrefs.Kind.SET)
        assertEquals(v, AndroidPrefs.fromDesktop(desktop, kinds))
        // A value that isn't its kind is left out, never written as something the phone would fail on.
        assertEquals(emptyMap<String, AndroidPrefs.Value>(), AndroidPrefs.fromDesktop(mapOf("on" to "maybe"), kinds))
        // Text the phone's file can't hold is dropped; tabs and line breaks survive.
        val odd = mapOf("k" to AndroidPrefs.Value(AndroidPrefs.Kind.STRING, "a\u0001b\tc\nd"))
        assertEquals("ab\tc\nd", AndroidPrefs.read(AndroidPrefs.write(odd).byteInputStream())["k"]?.text)
    }

    @Test fun aPreferenceFileNeverReachesOutside() {
        val xxe = """<?xml version="1.0"?>
<!DOCTYPE map [<!ENTITY x SYSTEM "file:///C:/Windows/win.ini">]>
<map><string name="k">&x;</string></map>"""
        try {
            AndroidPrefs.read(xxe.byteInputStream())
            fail("a file with a DOCTYPE was read")
        } catch (_: Exception) {
        }
    }
}
