package desktop.signin

import desktop.test.TestSettings
import com.prism.music.data.prefs.SettingsRepository
import desktop.signin.connect.PairingStore
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Signing in from a phone backup: only its Accounts part is used (temporary reader until PhoneBackup lands). */
class BackupSignInTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var settings: SettingsRepository
    private lateinit var controller: SignInController

    @Before fun setUp() {
        assumeTrue("DPAPI is Windows only", System.getProperty("os.name").startsWith("Windows"))
        val dir = tmp.newFolder("data")
        settings = TestSettings.fresh()
        controller = SignInController(SignInStore(settings, dir), PairingStore(dir), name = "Prism on TEST-PC")
    }

    /** A backup as the phone writes one (data/Backup.kt): the manifest, then settings.json with tagged values. */
    private fun backup(parts: List<String>?, values: Map<String, String>, name: String = "backup.zip"): File {
        val f = tmp.root.resolve(name)
        ZipOutputStream(f.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("prism-backup.json"))
            val partsJson = parts?.joinToString(",", "[", "]") { "\"$it\"" } ?: "null"
            zip.write("""{"format":2,"app":"com.prism.music","versionCode":71,"versionName":"1.8.9","createdAt":1,"parts":$partsJson}""".toByteArray())
            zip.closeEntry()
            if (values.isNotEmpty()) {
                zip.putNextEntry(ZipEntry("settings.json"))
                zip.write(Json.encodeToString(MapSerializer(String.serializer(), String.serializer()), values).toByteArray())
                zip.closeEntry()
            }
            zip.putNextEntry(ZipEntry("databases/prism.db"))
            zip.write(ByteArray(64))
            zip.closeEntry()
        }
        return f
    }

    private val phoneSettings = mapOf("dark_theme" to "b:true", "lyrics_size" to "f:1.2", "discord_token" to "s:not-taken")

    @Test fun signsInFromABackupWithAccounts() {
        val r = controller.signInFromBackup(backup(listOf("SETTINGS", "ACCOUNTS"), FakeSignIn.tagged + phoneSettings))
        assertEquals("Test Listener", (r as SignInResult.Done).account.name)
        assertEquals(FakeSignIn.COOKIE, settings.current.cookie)
        assertEquals(1, settings.current.authUser)
        assertTrue(controller.store.signedIn)
    }

    @Test fun aBackupWithoutAccountsSaysSo() {
        val noPart = controller.signInFromBackup(backup(listOf("SETTINGS", "LIBRARY"), phoneSettings))
        assertEquals(SignInResult.Refused(SignInStrings.NO_SIGN_IN), noPart)
        // The part ticked, but no sign-in in it (the phone wasn't signed in).
        val empty = controller.signInFromBackup(backup(listOf("SETTINGS", "ACCOUNTS"), phoneSettings, "b2.zip"))
        assertEquals(SignInResult.Refused(SignInStrings.NO_SIGN_IN), empty)
        // Values said to be Accounts, but the part isn't in the list: not taken.
        val notListed = controller.signInFromBackup(backup(listOf("SETTINGS"), FakeSignIn.tagged, "b3.zip"))
        assertEquals(SignInResult.Refused(SignInStrings.NO_SIGN_IN), notListed)
        assertFalse(controller.store.signedIn)
        assertEquals("", settings.current.cookie)
    }

    @Test fun somethingElseIsNotABackup() {
        val txt = tmp.newFile("notes.zip").apply { writeText("hello") }
        assertEquals(SignInResult.Refused(SignInStrings.NOT_A_BACKUP), controller.signInFromBackup(txt))
        val zipWithoutManifest = tmp.root.resolve("other.zip").also { f ->
            ZipOutputStream(f.outputStream()).use { it.putNextEntry(ZipEntry("readme.txt")); it.write("hi".toByteArray()); it.closeEntry() }
        }
        assertEquals(SignInResult.Refused(SignInStrings.NOT_A_BACKUP), controller.signInFromBackup(zipWithoutManifest))
        assertEquals(SignInResult.Refused(SignInStrings.NOT_A_BACKUP), controller.signInFromBackup(tmp.root.resolve("missing.zip")))
    }

    @Test fun aBackupFromBefore178HoldsNoValues() {
        // No parts list: it brought the settings store's own file, which the desktop doesn't read.
        assertEquals(SignInResult.Refused(SignInStrings.NO_SIGN_IN), controller.signInFromBackup(backup(null, emptyMap())))
    }
}
