package desktop.data.backup

import android.content.FilePrefs
import com.prism.music.data.spotify.SessionToken
import com.prism.music.data.spotify.SpotifyStore
import desktop.data.DesktopDatabase
import desktop.services.SealedPrefs
import desktop.spotify.DesktopSpotify
import desktop.spotify.SpotifyCookieJar
import desktop.spotify.SpotifyWebSessionTest
import desktop.spotify.WebCookie
import org.junit.After
import org.junit.Test
import java.io.File
import java.util.zip.ZipFile
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * "Sign in to Spotify" (B7) in backups: a backup made while signed in, with every part, holds neither the session's
 * cookies, its token, nor anything of a browser profile; the switches travel (Accounts), as on the phone. Made-up values.
 */
class SpotifySignInBackupTest {
    private var dir: File? = null
    private var db: DesktopDatabase? = null

    @After fun close() {
        db?.close()
        dir?.deleteRecursively()
    }

    @Test fun aBackupHoldsNoSpotifySessionCookieOrToken() {
        val d = BackupKit.newDataDir("spotify-web").also { dir = it }
        val database = DesktopDatabase.open(File(d, "prism.db")).also { db = it }
        BackupKit.fillFiles(d)
        val cookie = "MADEUP-BACKUP-COOKIE-41"
        val token = "MADEUP-BACKUP-TOKEN-41"
        val profileCookie = "MADEUP-PROFILE-COOKIE-41"
        assertTrue(SpotifyCookieJar(File(d, "accounts/${SpotifyCookieJar.FILE}"), SpotifyWebSessionTest.XorProtector).save(listOf(WebCookie("sp_dc", cookie, ".spotify.com"))))
        val store = SpotifyStore(
            SealedPrefs(File(d, "accounts/${SpotifyStore.AUTH_PREFS}.bin"), SpotifyWebSessionTest.XorProtector),
            FilePrefs(File(d, "prefs/${SpotifyStore.PREFS}.json")), DesktopSpotify.PlainBox,
        )
        store.saveSession(SessionToken(token, 1_900_000_000_000L))
        store.prefs.edit().putBoolean("on_likes", true).apply()
        // A browser profile left by a crash.
        File(d, "web/pdeadbeef/Default/Cookies").apply { parentFile.mkdirs(); writeText(profileCookie) }

        val out = File(d.parentFile, "${d.name}-backup.zip")
        try {
            DesktopBackup(d, database, BackupKit.settingsWithChoices(d), versionName = "1.8.9.6").export(out, BackupKit.ALL)
            ZipFile(out).use { z ->
                val names = z.entries().toList().map { it.name }
                assertFalse(names.any { "spotify_web" in it || "spotify_auth" in it || "/web/" in it || it.startsWith("web/") }, names.toString())
                for (e in z.entries()) {
                    val text = z.getInputStream(e).use { it.readBytes() }.decodeToString()
                    listOf(cookie, token, profileCookie).forEach { assertFalse(it in text, "$it in ${e.name}") }
                }
                assertTrue(names.any { "spotify" in it }, "the switches travel with Accounts: $names")
            }
        } finally {
            out.delete()
        }
    }
}
