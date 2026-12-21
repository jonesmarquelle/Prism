package desktop.data.backup

import com.prism.music.data.prefs.SettingsRepository
import desktop.data.DesktopDatabase
import desktop.data.DesktopSettings
import desktop.data.backup.BackupKit.ALL
import desktop.data.backup.BackupKit.COOKIE
import desktop.data.backup.BackupKit.COOKIE_MARK
import desktop.signin.Protector
import desktop.signin.SignInStore
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * Backing up and restoring on the desktop (desktop.data.backup): the phone's format both ways, a restore that is
 * checked whole before anything changes and put in place at the next start, and the sign-in that never lands in the
 * settings file. All data is made up.
 */
class DesktopBackupTest {
    private val opened = mutableListOf<AutoCloseable>()
    private fun <T : AutoCloseable> T.closeLater(): T = also { opened += it }

    @After fun closeAll() {
        opened.asReversed().forEach { runCatching { it.close() } }
        PendingRestore.onStep = {}
        PendingRestore.cutOff = false
    }

    /** A desktop with everything a backup carries; its database stays open, as in the running app. */
    private class Desktop(val dir: File, val db: DesktopDatabase, val settings: SettingsRepository) {
        fun backup(parts: Set<BackupPart> = ALL, to: File = File(dir.parentFile, "${dir.name}-backup.zip")): File =
            to.also { DesktopBackup(dir, db, settings, versionName = "1.8.9.6").export(it, parts) }
    }

    private fun desktop(name: String, tag: String = "Gym"): Desktop {
        val dir = BackupKit.newDataDir(name)
        val db = DesktopDatabase.open(File(dir, "prism.db")).closeLater()
        BackupKit.fillDatabase(db, tag)
        BackupKit.fillFiles(dir)
        return Desktop(dir, db, BackupKit.settingsWithChoices(dir))
    }

    /** Settings as values without the sign-in, for comparing. */
    private fun settingsOf(dir: File): Map<String, String> = runBlocking { DesktopSettings.open(dir).forBackup(settings = true, accounts = false) }

    /** What [dir] holds that a restore replaces, the database's bytes and scratch folders left out. */
    private fun liveFiles(dir: File) = BackupKit.snapshotFiles(dir) { rel ->
        rel.startsWith("prism.db") || rel.startsWith("datastore/") || rel.startsWith("kept/") || rel.startsWith("work/")
    }

    @Test fun desktopToZipToDesktopIsIdentical() {
        val a = desktop("a")
        val zip = a.backup()
        a.db.close()

        // Another computer with a library and files of its own: all of it is replaced.
        val b = BackupKit.newDataDir("b")
        DesktopDatabase.open(File(b, "prism.db")).use { BackupKit.fillDatabase(it, tag = "Other tag") }
        File(b, "prefs").mkdirs(); File(b, "prefs/for_you_feedback.json").writeText("""{"state":"other"}""")
        File(b, "phone/files/library").mkdirs(); File(b, "phone/files/library/prism.json").writeText("other")

        val r = BackupKit.restore(zip, b)
        assertTrue("restored: $r", r is PendingRestore.Result.Done)
        assertEquals(BackupKit.contents(File(a.dir, "prism.db")), BackupKit.contents(File(b, "prism.db")))
        assertEquals(liveFiles(a.dir), liveFiles(b))
        assertEquals(settingsOf(a.dir), settingsOf(b))
        // The sign-in comes back as values for the sealed store, not in the settings.
        val accounts = (r as PendingRestore.Result.Done).accounts!!
        assertEquals("s:$COOKIE", accounts["cookie"])
        assertEquals("s:Made-up Listener", accounts["account_name"])
        // Nothing of the restore is left behind; the replaced database is kept.
        assertFalse(File(b, BackupRestore.PENDING).exists())
        assertFalse(File(b, PendingRestore.PREVIOUS).exists())
        assertEquals(1, File(b, "kept").listFiles()!!.count { it.name.startsWith("before-restore-") })

        // A backup of the restored computer holds exactly what the first did (the database by its rows, above).
        val again = DesktopDatabase.open(File(b, "prism.db")).closeLater()
        val zip2 = Desktop(b, again, DesktopSettings.open(b)).backup(to = File(b.parentFile, "b-again.zip"))
        // The settings: the restored computer's sign-in is the sealed store's to put back, so compare without it.
        val skip = { n: String -> n == PhoneBackup.MANIFEST || n == PhoneBackup.DB_ENTRY || n == PhoneBackup.SETTINGS_ENTRY }
        assertEquals(BackupKit.entries(zip, skip), BackupKit.entries(zip2, skip))
    }

    @Test fun onlyThePickedPartsAreReplaced() {
        val a = desktop("a")
        val zip = a.backup(setOf(BackupPart.SETTINGS))
        a.db.close()
        val b = desktop("b", tag = "Mine")
        b.db.close()
        val before = BackupKit.contents(File(b.dir, "prism.db"))
        val historyFiles = listOf("prefs/for_you_feedback.json", "prefs/exclusions.json", "loudness.properties", "phone/files/rewind/2025.json")
            .associateWith { File(b.dir, it).readBytes().toList() }

        val r = BackupKit.restore(zip, b.dir)
        assertTrue(r is PendingRestore.Result.Done)
        assertNull("Accounts wasn't in it: the sign-in stays", (r as PendingRestore.Result.Done).accounts)
        assertEquals(before, BackupKit.contents(File(b.dir, "prism.db")))
        historyFiles.forEach { (rel, bytes) -> assertEquals(rel, bytes, File(b.dir, rel).readBytes().toList()) }
        assertEquals(settingsOf(a.dir), settingsOf(b.dir))
    }

    @Test fun historyAloneKeepsThisComputersTagsAndLibraryAloneKeepsItsPlays() {
        val a = desktop("a", tag = "Backup tag")
        val history = a.backup(setOf(BackupPart.HISTORY), File(a.dir.parentFile, "a-history.zip"))
        val library = a.backup(setOf(BackupPart.LIBRARY), File(a.dir.parentFile, "a-library.zip"))
        a.db.close()

        val b = desktop("b", tag = "My tag")
        b.db.write { r -> r.plays().insert(com.prism.music.data.db.PlayEventEntity(songId = "aaaaaaaaaaa", timestamp = 9_000, playedMs = 1_000)) }
        b.db.close()
        assertTrue(BackupKit.restore(history, b.dir) is PendingRestore.Result.Done)
        val afterHistory = BackupKit.contents(File(b.dir, "prism.db"))
        assertEquals(BackupKit.contents(File(a.dir, "prism.db"))[1], afterHistory[1])
        assertEquals(listOf("My tag|aaaaaaaaaaa|10"), afterHistory[2])

        assertTrue(BackupKit.restore(library, b.dir) is PendingRestore.Result.Done)
        val afterLibrary = BackupKit.contents(File(b.dir, "prism.db"))
        assertEquals(afterHistory[1], afterLibrary[1])
        assertEquals(listOf("Backup tag|aaaaaaaaaaa|10"), afterLibrary[2])
    }

    @Test fun aPhoneBackupRestoresAndGoesBackOutAsThePhonesFiles() {
        val work = BackupKit.newDataDir("phone-work")
        val zip = BackupKit.phoneBackup(File(work, "phone.zip"), work)
        val b = BackupKit.newDataDir("b")
        val r = BackupKit.restore(zip, b)
        assertTrue("restored: $r", r is PendingRestore.Result.Done)
        val staged = (r as PendingRestore.Result.Done).staged
        assertFalse(staged.desktopMade)
        assertEquals(ALL, staged.partSet)

        // The phone's database, with its tag.
        val rows = BackupKit.contents(File(b, "prism.db"))
        assertTrue(rows[0].any { it.startsWith("ddddddddddd|Made-up Phone Song") })
        assertEquals(listOf("Phone tag|ddddddddddd|3"), rows[2])
        // The preference files the desktop keeps itself, read from the phone's (its kinds turned to the desktop's text).
        assertEquals(mapOf("artists" to """[{"id":"UCmadeup","name":"Made & Up"}]"""), DesktopBackup.readPrefs(File(b, "prefs/exclusions.json")))
        assertEquals(mapOf("basis" to "phone-look", "seasons_ended" to """["winter-2025"]"""), DesktopBackup.readPrefs(File(b, "looks/looks.json")))
        assertEquals(mapOf("pack" to "CLASSIC", "like_star" to "true"), DesktopBackup.readPrefs(File(b, "looks/icon_style.json")))
        // What the desktop has no use for yet is kept as it came.
        val phoneZip = BackupKit.entries(zip)
        for (n in listOf("shared_prefs/artist_prefs.xml", "files/library/prism.json", "files/rewind/2025.json")) {
            assertEquals(n, phoneZip.getValue(n), File(b, "phone/$n").readBytes().toList())
        }
        // Never taken: downloads, the other accounts' keys, Discord's sign-in, the old settings store.
        for (n in listOf("files/downloads", "files/account", "files/datastore", "shared_prefs/lastfm.xml", "shared_prefs/discord.xml", "shared_prefs/download_skips.xml")) {
            assertFalse(n, File(b, "phone/$n").exists())
        }
        assertFalse(File(b, "phone/files/library/tags.json").exists())
        // The settings, and the sign-in for the sealed store.
        val s = settingsOf(b)
        assertEquals("s:teal", s["made_up_choice"])
        assertEquals("b:false", s["made_up_switch"])
        assertEquals("S:[\"x\"]", s["made_up_pins"])
        assertEquals("s:$COOKIE", r.accounts!!["cookie"])

        // And out again for the phone: every file the phone gave back at its own place, the desktop's own as the phone's files.
        val db = DesktopDatabase.open(File(b, "prism.db")).closeLater()
        val out = File(work, "back-to-phone.zip").also { DesktopBackup(b, db, DesktopSettings.open(b)).export(it, ALL) }
        val back = BackupKit.entries(out)
        for (n in listOf("shared_prefs/artist_prefs.xml", "files/library/prism.json", "files/rewind/2025.json")) assertEquals(n, phoneZip.getValue(n), back.getValue(n))
        val exclusions = AndroidPrefs.read(back.getValue("shared_prefs/exclusions.xml").toByteArray().inputStream())
        assertEquals(AndroidPrefs.Value(AndroidPrefs.Kind.STRING, """[{"id":"UCmadeup","name":"Made & Up"}]"""), exclusions["artists"])
        val looks = AndroidPrefs.read(back.getValue("shared_prefs/looks.xml").toByteArray().inputStream())
        assertEquals(AndroidPrefs.Value(AndroidPrefs.Kind.SET, set = listOf("winter-2025")), looks["seasons_ended"])
        val icons = AndroidPrefs.read(back.getValue("shared_prefs/icon_style.xml").toByteArray().inputStream())
        assertEquals(AndroidPrefs.Kind.BOOLEAN, icons["like_star"]?.kind)
        assertTrue(back.containsKey(PhoneBackup.DB_ENTRY))
        assertTrue(back.containsKey(BackupLibrary.TAGS_ENTRY))
        // The desktop's backup reads as a phone backup (the phone's own reader, as the desktop has it).
        PhoneBackup.read(out, work).use { p ->
            assertEquals(ALL, p.parts)
            assertEquals("teal", p.settings["made_up_choice"])
            // Not signed in here (the restored sign-in is the sealed store's to put in): none goes out.
            assertNull(p.settings["cookie"])
        }
    }

    @Test fun aDamagedOrCutShortBackupChangesNothing() {
        val a = desktop("a")
        val good = a.backup()
        a.db.close()
        val b = desktop("b", tag = "Mine")
        b.db.close()
        val before = liveFiles(b.dir)
        val dbBefore = BackupKit.contents(File(b.dir, "prism.db"))
        val settingsBefore = settingsOf(b.dir)

        fun refused(zip: File) {
            try {
                BackupRestore.stage(zip, b.dir)
                fail("${zip.name} was staged")
            } catch (e: PhoneBackupException) {
                // In the listener's words.
                assertEquals("That file isn't a Prism backup", e.message)
            }
            assertFalse(BackupRestore.isPending(b.dir))
            assertFalse(File(b.dir, BackupRestore.PENDING).exists())
            assertEquals(PendingRestore.Result.Nothing, PendingRestore.apply(b.dir))
            assertEquals(before, liveFiles(b.dir))
            assertEquals(dbBefore, BackupKit.contents(File(b.dir, "prism.db")))
            assertEquals(settingsBefore, settingsOf(b.dir))
        }

        // Cut short at several places (a download that stopped, a copy to a full drive).
        val bytes = good.readBytes()
        for (keep in listOf(0.3, 0.6, 0.9, 0.99)) refused(File(b.dir.parentFile, "cut-$keep.zip").also { it.writeBytes(bytes.copyOf((bytes.size * keep).toInt())) })
        // A stored entry with a changed byte: only its checksum tells.
        val entries = BackupKit.entries(good).mapValues { it.value.toByteArray() }.toList()
        val stored = BackupKit.zip(File(b.dir.parentFile, "stored.zip"), *entries.toTypedArray(), stored = setOf("desktop/prefs/exclusions.json"))
        val raw = stored.readBytes()
        val at = String(raw, Charsets.ISO_8859_1).indexOf("ccccccccccc")
        assertTrue(at > 0)
        raw[at] = 'x'.code.toByte()
        refused(File(b.dir.parentFile, "flipped.zip").also { it.writeBytes(raw) })
        // A database that isn't one.
        refused(BackupKit.zip(File(b.dir.parentFile, "baddb.zip"), *(entries.filter { it.first != PhoneBackup.DB_ENTRY } +
            (PhoneBackup.DB_ENTRY to ByteArray(4096) { 1 })).toTypedArray()))
        // Not a zip at all.
        refused(File(b.dir.parentFile, "junk.zip").also { it.writeText("not a backup") })
    }

    @Test fun aRestoreThatFailsHalfWayIsUndone() {
        val a = desktop("a")
        val zip = a.backup()
        a.db.close()
        val b = desktop("b", tag = "Mine")
        runBlocking { b.settings.editNow { it[androidx.datastore.preferences.core.stringPreferencesKey("made_up_choice")] = "teal" } }
        b.db.close()
        val before = liveFiles(b.dir)
        val dbBefore = BackupKit.contents(File(b.dir, "prism.db"))
        val settingsBefore = settingsOf(b.dir)
        assertNotEquals("this computer's settings differ from the backup's", settingsOf(a.dir), settingsBefore)

        for (step in listOf("database", "prefs", "own", "phone", "open", "settings", "done")) {
            BackupRestore.stage(zip, b.dir)
            PendingRestore.onStep = { if (it == step) throw java.io.IOException("made-up failure at $step") }
            val r = PendingRestore.apply(b.dir)
            assertTrue("$step: $r", r is PendingRestore.Result.Failed)
            assertEquals(step, before, liveFiles(b.dir))
            assertEquals(step, dbBefore, BackupKit.contents(File(b.dir, "prism.db")))
            assertEquals(step, settingsBefore, settingsOf(b.dir))
            assertFalse(File(b.dir, PendingRestore.PREVIOUS).exists())
            assertFalse(File(b.dir, BackupRestore.PENDING).exists())
        }
        // And still opens as it was.
        DesktopDatabase.open(File(b.dir, "prism.db")).close()
    }

    @Test fun aRestoreCutOffHalfWayIsUndoneAtTheNextStart() {
        val a = desktop("a")
        val zip = a.backup()
        a.db.close()
        val b = desktop("b", tag = "Mine")
        b.db.close()
        val before = liveFiles(b.dir)
        val dbBefore = BackupKit.contents(File(b.dir, "prism.db"))

        BackupRestore.stage(zip, b.dir)
        // The computer stops after the files moved and before the database was checked: nothing is undone then.
        PendingRestore.cutOff = true
        PendingRestore.onStep = { if (it == "open") throw IllegalStateException("power cut") }
        try { PendingRestore.apply(b.dir); fail() } catch (_: IllegalStateException) {}
        PendingRestore.cutOff = false
        PendingRestore.onStep = {}
        assertTrue(File(b.dir, PendingRestore.PREVIOUS).exists())

        // The next start puts everything back.
        assertTrue(PendingRestore.apply(b.dir) is PendingRestore.Result.Failed)
        assertEquals(before, liveFiles(b.dir))
        assertEquals(dbBefore, BackupKit.contents(File(b.dir, "prism.db")))
        assertFalse(File(b.dir, PendingRestore.PREVIOUS).exists())
        assertFalse(File(b.dir, BackupRestore.PENDING).exists())
    }

    @Test fun aRestoreCutOffAfterTheSettingsWereWrittenIsUndoneAtTheNextStart() {
        val a = desktop("a")
        val zip = a.backup()
        a.db.close()
        val b = desktop("b", tag = "Mine")
        runBlocking { b.settings.editNow { it[androidx.datastore.preferences.core.stringPreferencesKey("made_up_choice")] = "teal" } }
        b.db.close()
        val before = liveFiles(b.dir)
        val settingsBefore = settingsOf(b.dir)
        assertNotEquals("this computer's settings differ from the backup's", settingsOf(a.dir), settingsBefore)

        BackupRestore.stage(zip, b.dir)
        // The computer stops right after the settings were written, before the restore was marked done.
        PendingRestore.cutOff = true
        PendingRestore.onStep = { if (it == "done") throw IllegalStateException("power cut") }
        try { PendingRestore.apply(b.dir); fail() } catch (_: IllegalStateException) {}
        PendingRestore.cutOff = false
        PendingRestore.onStep = {}

        assertTrue(PendingRestore.apply(b.dir) is PendingRestore.Result.Failed)
        assertEquals("this computer's settings come back", settingsBefore, settingsOf(b.dir))
        assertEquals(before, liveFiles(b.dir))
        assertFalse(File(b.dir, PendingRestore.PREVIOUS).exists())
    }

    @Test fun theSignInNeverLandsInTheSettingsFile() {
        val work = BackupKit.newDataDir("work")
        val zip = BackupKit.phoneBackup(File(work, "phone.zip"), work)
        val b = BackupKit.newDataDir("b")
        val r = BackupKit.restore(zip, b) as PendingRestore.Result.Done
        val settingsFile = DesktopSettings.file(b)
        assertTrue(settingsFile.isFile)

        // The sign-in goes through the sealed store (a stand-in for Windows' protection here).
        val settings = DesktopSettings.open(b)
        val store = SignInStore(settings, b, XorProtector)
        restoreSignIn(store, r.accounts!!)
        assertEquals("Made-up Phone Listener", store.account.value?.name)
        assertEquals(COOKIE, settings.current.cookie)
        runBlocking { settings.editNow { } }
        // In memory and sealed, never in the settings file or any other plain file.
        assertNotNull(File(b, SignInStore.FILE).takeIf { it.isFile })
        b.walkTopDown().filter { it.isFile }.forEach { f ->
            assertFalse("${f.name} holds the cookie", String(f.readBytes(), Charsets.ISO_8859_1).contains(COOKIE_MARK))
        }

        // A backup without Accounts never carries it; one with Accounts does, only in settings.json, as the phone's does.
        val db = DesktopDatabase.open(File(b, "prism.db")).closeLater()
        val writer = DesktopBackup(b, db, settings)
        val noAccounts = File(work, "no-accounts.zip").also { writer.export(it, ALL - BackupPart.ACCOUNTS) }
        BackupKit.entries(noAccounts).forEach { (n, bytes) -> assertFalse(n, String(bytes.toByteArray(), Charsets.ISO_8859_1).contains(COOKIE_MARK)) }
        val withAccounts = File(work, "accounts.zip").also { writer.export(it, ALL) }
        assertEquals(listOf(PhoneBackup.SETTINGS_ENTRY), BackupKit.entries(withAccounts).filter { (_, b) -> String(b.toByteArray(), Charsets.ISO_8859_1).contains(COOKIE_MARK) }.keys.toList())

        // A backup made signed out signs this computer out when its Accounts are restored (the phone's rule).
        restoreSignIn(store, emptyMap())
        assertNull(store.account.value)
        assertEquals("", settings.current.cookie)
    }

    @Test fun theBackupFileIsWholeOrNotThere() {
        org.junit.Assume.assumeTrue("Windows' file locks", System.getProperty("os.name").startsWith("Windows"))
        val a = desktop("a")
        val target = File(BackupKit.newDataDir("out"), "a-whole.zip")
        // A backup that fails half way (a file it takes is locked by another program) leaves no half file.
        java.io.RandomAccessFile(File(a.dir, "loudness.properties"), "rw").channel.use { ch ->
            ch.lock().use {
                try { a.backup(to = target); fail("backed up a locked file") } catch (_: java.io.IOException) {}
            }
        }
        assertFalse(target.exists())
        assertFalse(File(target.path + ".part").exists())
        // An earlier backup at the same place is left as it was.
        target.writeText("an earlier backup")
        java.io.RandomAccessFile(File(a.dir, "loudness.properties"), "rw").channel.use { ch ->
            ch.lock().use { runCatching { a.backup(to = target) } }
        }
        assertEquals("an earlier backup", target.readText())
    }

    /** Seals by flipping bits: a stand-in for Windows' protection, so the test runs anywhere. */
    private object XorProtector : Protector {
        override fun protect(plain: ByteArray) = ByteArray(plain.size) { (plain[it].toInt() xor 0x5a).toByte() }
        override fun unprotect(sealed: ByteArray) = protect(sealed)
    }
}
