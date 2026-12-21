package com.prism.music

import com.prism.music.data.Backup
import com.prism.music.data.BackupPart
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Q10 (#149): a restore replaces only the parts the backup holds; a backup from before 1.7.8 still replaces all. */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [34], application = android.app.Application::class)
class BackupPartsTest {
    private val app = org.robolectric.RuntimeEnvironment.getApplication()
    private val files = app.filesDir
    private val data = files.parentFile!!

    private fun write(path: String, text: String) = File(data, path).apply { parentFile?.mkdirs(); writeText(text) }
    private fun read(path: String) = File(data, path).takeIf { it.exists() }?.readText()

    private fun phone() {
        write("shared_prefs/icon_style.xml", "old settings")
        write("shared_prefs/search.xml", "old searches")
        write("files/library/prism.json", "old library")
        write("files/looks/my-a.json", "old look")
        write("databases/prism.db", "old history")
        write("files/downloads/blob", "audio")
    }

    private fun stage(manifest: String, vararg files: Pair<String, String>) {
        write("files/restore_pending/prism-backup.json", manifest)
        files.forEach { (p, t) -> write("files/restore_pending/$p", t) }
    }

    @Test fun onlyTheBackupsPartsAreReplaced() {
        phone()
        stage(
            """{"format":2,"app":"${app.packageName}","parts":["SETTINGS"]}""",
            "shared_prefs/icon_style.xml" to "new settings",
            "files/looks/my-b.json" to "new look",
            "settings.json" to """{"theme_mode":"s:DARK"}""",
        )
        Backup.applyPending(app)
        assertEquals("new settings", read("shared_prefs/icon_style.xml"))
        assertEquals("new look", read("files/looks/my-b.json"))
        // Settings' own files go (the backup's replace them), everything else stays as it was.
        assertFalse(File(data, "files/looks/my-a.json").exists())
        assertEquals("old searches", read("shared_prefs/search.xml"))
        assertEquals("old library", read("files/library/prism.json"))
        assertEquals("old history", read("databases/prism.db"))
        assertEquals("audio", read("files/downloads/blob"))
        // The settings' values wait for the store to open.
        assertTrue(read("files/restore_settings.json")!!.contains("theme_mode"))
        assertFalse(File(files, "restore_pending").exists())
    }

    /** Phone/desktop sync: its store never goes in a backup, and a restore starts it afresh (a new sync identity). */
    @Test fun syncIsLeftOutAndARestoreStartsItAfresh() {
        phone()
        assertNull("files/sync isn't backed up", Backup.filePart(Backup.SYNC_DIR))
        write("files/sync/snapshot.json", "this phone's sync identity")
        write("files/sync/met-devices", "made-up-device\tpc\t1")
        stage(
            """{"format":2,"app":"${app.packageName}","parts":["LIBRARY"]}""",
            "files/library/prism.json" to """{"playlists":[]}""",
            // An older backup that held it anyway: never put back.
            "files/sync/snapshot.json" to "another phone's sync identity",
        )
        Backup.applyPending(app)
        assertFalse(File(files, "sync").exists())
        assertEquals("old history", read("databases/prism.db"))
    }

    /**
     * 1.8.3's library: smart playlists live in the library file, the Songs view's playlists ("Songs from") in
     * library_order: both come back with Library. Traits (tempo, key, energy) and romanized titles are in the database:
     * they stay with History.
     */
    @Test fun the183LibraryComesBackWithLibrary() {
        phone()
        write("shared_prefs/library_order.xml", "old songs-from")
        stage(
            """{"format":2,"app":"${app.packageName}","parts":["LIBRARY"]}""",
            "files/library/prism.json" to """{"playlists":[{"id":"smart-1","smart":{"rules":[]}}]}""",
            "shared_prefs/library_order.xml" to "new songs-from",
        )
        Backup.applyPending(app)
        assertTrue("smart playlists", read("files/library/prism.json")!!.contains("smart-1"))
        assertEquals("the Songs view's playlists", "new songs-from", read("shared_prefs/library_order.xml"))
        assertEquals("traits stay with the history", "old history", read("databases/prism.db"))
        assertEquals("old settings", read("shared_prefs/icon_style.xml"))
    }

    @Test fun anOldBackupReplacesEverythingButDownloads() {
        phone()
        write("datastore/prism_settings.preferences_pb", "old store")
        stage(
            """{"format":1,"app":"${app.packageName}","withDownloads":false}""",
            "shared_prefs/icon_style.xml" to "new settings",
            "datastore/prism_settings.preferences_pb" to "new store",
            "databases/prism.db" to "new history",
        )
        Backup.applyPending(app)
        assertEquals("new settings", read("shared_prefs/icon_style.xml"))
        assertEquals("new store", read("datastore/prism_settings.preferences_pb"))
        assertEquals("new history", read("databases/prism.db"))
        assertFalse(File(data, "shared_prefs/search.xml").exists())
        assertFalse(File(data, "files/library/prism.json").exists())
        assertEquals("audio", read("files/downloads/blob"))
    }

    /** Settings travel as values; the sign-in only with "Accounts", and restoring settings alone keeps the sign-in here. */
    @Test fun settingsTravelWithoutTheSignIn(): Unit = kotlinx.coroutines.runBlocking {
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default)
        val settings = com.prism.music.data.prefs.SettingsRepository(app, scope)
        // The settings store is one per process: what this test writes is cleared after it, or later test classes
        // (LookTest) would find a signed-in account.
        try { settingsTravel(settings) } finally { settings.editNow { it.clear() } }
    }

    private suspend fun settingsTravel(settings: com.prism.music.data.prefs.SettingsRepository) {
        settings.saveAccount("SID=secret", "visitor", "sync")
        settings.editNow { it[androidx.datastore.preferences.core.booleanPreferencesKey("pure_black")] = true }
        val shared = settings.forBackup(settings = true, accounts = false)
        assertEquals("b:true", shared["pure_black"])
        assertFalse("the sign-in stays out", "cookie" in shared)
        assertTrue("cookie" in settings.forBackup(settings = false, accounts = true))
        // Restored elsewhere: the settings come in, the sign-in already here stays.
        settings.saveAccount("SID=mine", "visitor2", "sync2")
        settings.editNow { it[androidx.datastore.preferences.core.booleanPreferencesKey("pure_black")] = false }
        settings.fromBackup(shared, settings = true, accounts = false)
        val now = settings.forBackup(settings = true, accounts = true)
        assertEquals("b:true", now["pure_black"])
        assertEquals("s:SID=mine", now["cookie"])
    }

    /**
     * Tags (1.8.3) are the library's but live in the database: restoring the history alone keeps this phone's tags
     * (read from its database before the backup's replaces it, and read back in at the start); with the library they're
     * the backup's.
     */
    @Test fun historyAloneKeepsThisPhonesTags() {
        fun phoneWithTags() {
            app.deleteDatabase("prism.db")
            val db = androidx.room.Room.databaseBuilder(app, com.prism.music.data.db.PrismDatabase::class.java, "prism.db").allowMainThreadQueries().build()
            kotlinx.coroutines.runBlocking {
                com.prism.music.data.TagStore(db, kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default), File(files, "library"))
                    .add("gym", listOf(com.prism.music.data.model.Song("a", "Alpha")))
            }
            db.close()
            File(files, "library/tags.json").delete()
        }
        phoneWithTags()
        stage("""{"format":2,"app":"${app.packageName}","parts":["HISTORY"]}""", "databases/prism.db" to "new history")
        Backup.applyPending(app)
        assertEquals("new history", read("databases/prism.db"))
        val kept = read("files/library/tags.json")!!
        assertTrue(kept, kept.contains("gym") && kept.contains("Alpha"))

        phoneWithTags()
        stage("""{"format":2,"app":"${app.packageName}","parts":["HISTORY","LIBRARY"]}""", "databases/prism.db" to "new history", "files/library/tags.json" to """{"tags":[]}""")
        Backup.applyPending(app)
        assertEquals("the backup's tags", """{"tags":[]}""", read("files/library/tags.json"))
        app.deleteDatabase("prism.db")
    }

    /**
     * #498 (1.8.7): a backup with only "Settings" ticked carried the YouTube Music sign-in, because the settings store's
     * own file (files/datastore) counted as a setting. No choice of parts takes that file, and without "Accounts" no
     * file in the backup holds the sign-in. Its values travel apart ([settingsTravelWithoutTheSignIn]).
     */
    @Test fun noBackupTakesTheSettingsStoresOwnFile() {
        phone()
        write("files/datastore/prism_settings.preferences_pb", "cookie SID=abc; SAPISID=secret; __Secure-1PSID=x")
        write("files/diagnostics/audio.log", "Account: signed in")
        write("files/crashes/last.txt", "a crash")
        write("files/canvas_clips/a.mp4", "video")
        write("shared_prefs/premium_quality.xml", "seen_for")
        write("shared_prefs/widget_state.xml", "last song")
        write("files/account/profile.json", "the account's own folder")
        val all = BackupPart.entries
        for (mask in 0 until (1 shl all.size)) {
            val parts = all.filterIndexed { i, _ -> mask and (1 shl i) != 0 }.toSet()
            val taken = Backup.filesToBackUp(data, files, parts)
            val names = taken.map { it.relativeTo(data).invariantSeparatorsPath }
            assertFalse("$parts takes the settings store: $names", names.any { it.startsWith("files/datastore/") })
            assertFalse("$parts takes this phone's own state: $names", names.any {
                it.startsWith("files/diagnostics/") || it.startsWith("files/crashes/") || it.startsWith("files/canvas_clips/") ||
                    it == "shared_prefs/premium_quality.xml" || it == "shared_prefs/widget_state.xml"
            })
            taken.forEach { f -> assertFalse("$parts: ${f.name} holds the sign-in", f.readText().contains("SAPISID")) }
            if (BackupPart.ACCOUNTS !in parts) assertFalse("$parts takes the account's folder", names.any { it.startsWith("files/account/") })
        }
        // What "Settings" is for still goes.
        val settingsOnly = Backup.filesToBackUp(data, files, setOf(BackupPart.SETTINGS)).map { it.relativeTo(data).invariantSeparatorsPath }
        assertTrue(settingsOnly.toString(), "shared_prefs/icon_style.xml" in settingsOnly && "files/looks/my-a.json" in settingsOnly)
    }

    /**
     * I341 (#831): "Settings & looks" came to over 500 MB because work and cache folders under files/ counted as Settings.
     * They stay out; what the listener chose (their Looks, a picked font, picked background photos) stays in and restores.
     */
    @Test fun settingsBackupLeavesWorkAndCacheFoldersOut() {
        phone()
        val out = listOf("lyrics-tags/a.flac", "seasonal/covers/x.jpg", "autoeq/INDEX.md", "karaoke/ref-1.bin")
        val kept = listOf("looks/my-a.json", "fonts/app.ttf", "backdrops/home-1.jpg")
        (out + kept).forEach { write("files/$it", "data") }
        for (parts in listOf(setOf(BackupPart.SETTINGS), BackupPart.entries.toSet())) {
            val names = Backup.filesToBackUp(data, files, parts).map { it.relativeTo(data).invariantSeparatorsPath }
            out.forEach { assertFalse("$parts takes $it: $names", "files/$it" in names) }
            kept.forEach { assertTrue("$parts leaves out $it: $names", "files/$it" in names) }
        }
        // And a restore of such a backup still puts the chosen things back.
        stage(
            """{"format":2,"app":"${app.packageName}","parts":["SETTINGS"]}""",
            "files/looks/my-b.json" to "look b",
            "files/fonts/app.ttf" to "font",
        )
        Backup.applyPending(app)
        assertEquals("look b", read("files/looks/my-b.json"))
        assertEquals("font", read("files/fonts/app.ttf"))
    }

    /** A backup made by 1.7.8 to 1.8.6 with "Settings" holds that file: restored, this phone keeps its own sign-in. */
    @Test fun anOlderSettingsBackupsStoreFileIsNotRestored() {
        phone()
        write("files/datastore/prism_settings.preferences_pb", "mine")
        stage(
            """{"format":2,"app":"${app.packageName}","parts":["SETTINGS"]}""",
            "shared_prefs/icon_style.xml" to "new settings",
            "files/datastore/prism_settings.preferences_pb" to "theirs, signed in",
            "settings.json" to """{"theme_mode":"s:DARK"}""",
        )
        Backup.applyPending(app)
        assertEquals("mine", read("files/datastore/prism_settings.preferences_pb"))
        assertEquals("new settings", read("shared_prefs/icon_style.xml"))
        // With "Accounts" too it still comes as values, never as the file.
        stage(
            """{"format":2,"app":"${app.packageName}","parts":["SETTINGS","ACCOUNTS"]}""",
            "files/datastore/prism_settings.preferences_pb" to "theirs, signed in",
            "settings.json" to """{"cookie":"s:SID=theirs"}""",
        )
        Backup.applyPending(app)
        assertEquals("mine", read("files/datastore/prism_settings.preferences_pb"))
        assertTrue(read("files/restore_settings.json")!!.contains("SID=theirs"))
    }

    private fun openDb(name: String = "prism.db") =
        androidx.room.Room.databaseBuilder(app, com.prism.music.data.db.PrismDatabase::class.java, name).allowMainThreadQueries().build()

    private val mine = com.prism.music.data.db.TransitionEntity("PL1", "a", "b", 170_000, 12_000, 8_000, "filter_out", true, changedAt = 7L, usedAt = 9L)
    private val theirs = com.prism.music.data.db.TransitionEntity("PL2", "x", "y", 60_000, 1_000, 4_000, "cut", false, changedAt = 3L, usedAt = 0L)

    /** This phone's database with [rows] as its transitions. */
    private fun phoneWithTransitions(vararg rows: com.prism.music.data.db.TransitionEntity) {
        app.deleteDatabase("prism.db")
        openDb().also { db -> kotlinx.coroutines.runBlocking { db.transitions().putAll(rows.toList()) }; db.close() }
    }

    /** What the app does at the next start: the restored transitions read in ([AppContainer]); then this phone's rows. */
    private fun transitionsAfterStart(): List<com.prism.music.data.db.TransitionEntity> {
        val db = openDb()
        try {
            val store = com.prism.music.data.TransitionStore(db.transitions(), kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default))
            return kotlinx.coroutines.runBlocking {
                store.readPending(File(files, "library/" + com.prism.music.data.TransitionStore.PENDING))
                store.export().rows
            }
        } finally { db.close() }
    }

    /**
     * 1.8.8 Mix it yourself: the transitions belong to the playlists (Library) though they live in the database. A
     * restore of the Library alone brings the backup's (they were lost: the database stayed this phone's).
     */
    @Test fun transitionsComeBackWithTheLibrary() {
        phoneWithTransitions(mine)
        stage(
            """{"format":2,"app":"${app.packageName}","parts":["LIBRARY"]}""",
            "files/library/prism.json" to "new library",
            "files/library/transitions.json" to com.prism.music.data.TransitionStore.exportJson(com.prism.music.data.TransitionsFile(listOf(theirs))),
        )
        Backup.applyPending(app)
        assertEquals(listOf(theirs), transitionsAfterStart())
        assertFalse("read in once", File(files, "library/transitions.json").exists())
        // A backup of the Library never takes a restore's file not yet read in (the database's go as their own entry).
        write("files/library/transitions.json", "stale")
        assertFalse(Backup.filesToBackUp(data, files, setOf(BackupPart.LIBRARY)).any { it.name == "transitions.json" })
        File(files, "library/transitions.json").delete()
        app.deleteDatabase("prism.db")
    }

    /**
     * A restore of the History alone replaces the database, which holds the transitions: this phone's playlists stay,
     * so do their transitions (they were wiped, or swapped for the backup's).
     */
    @Test fun historyAloneKeepsThisPhonesTransitions() {
        // The backup's database, with its own transitions.
        app.deleteDatabase("backup-src.db")
        openDb("backup-src.db").also { db -> kotlinx.coroutines.runBlocking { db.transitions().put(theirs) }; db.close() }
        val copy = app.getDatabasePath("backup-src.db").readBytes()
        app.deleteDatabase("backup-src.db")
        phoneWithTransitions(mine)
        stage("""{"format":2,"app":"${app.packageName}","parts":["HISTORY"]}""")
        File(files, "restore_pending/databases").mkdirs()
        File(files, "restore_pending/databases/prism.db").writeBytes(copy)
        Backup.applyPending(app)
        assertEquals(listOf(mine), transitionsAfterStart())

        // With the Library too, they're the backup's.
        phoneWithTransitions(mine)
        stage(
            """{"format":2,"app":"${app.packageName}","parts":["HISTORY","LIBRARY"]}""",
            "files/library/transitions.json" to com.prism.music.data.TransitionStore.exportJson(com.prism.music.data.TransitionsFile(listOf(theirs))),
        )
        File(files, "restore_pending/databases").mkdirs()
        File(files, "restore_pending/databases/prism.db").writeBytes(copy)
        Backup.applyPending(app)
        assertEquals(listOf(theirs), transitionsAfterStart())
        app.deleteDatabase("prism.db")
    }

    @Test fun everyPrefsFileHasAPart() {
        assertEquals(null, Backup.filePart("datastore"))
        assertEquals(null, Backup.filePart("diagnostics"))
        assertEquals(null, Backup.prefsPart("premium_quality"))
        assertEquals(BackupPart.HISTORY, Backup.prefsPart("milestones"))
        assertEquals(BackupPart.HISTORY, Backup.prefsPart("search"))
        assertEquals(BackupPart.LIBRARY, Backup.prefsPart("artist_prefs"))
        assertEquals(BackupPart.SETTINGS, Backup.prefsPart("icon_style"))
        assertEquals(null, Backup.prefsPart("discord"))
        // Last session's songs, by id and name: not a setting, and over in six hours anyway.
        assertEquals(null, Backup.prefsPart("session_heard"))
        assertEquals(BackupPart.ACCOUNTS, Backup.filePart("account"))
        assertEquals(null, Backup.filePart("models"))
        // 1.8.7 §3.2: PlaysAs' learned pairings are YouTube's answers, learned again; its other sources keep their parts.
        assertEquals(null, Backup.filePart(com.prism.music.data.meta.PlaysAs.DIR))
        assertEquals(BackupPart.LIBRARY, Backup.prefsPart("song_versions"))
        assertEquals(BackupPart.DOWNLOADS, Backup.prefsPart("download_standins"))
    }

    /**
     * 1.8.9.6 (I274): a restore never turns Smart Downloads on by itself. A backup without its answer (made before
     * 1.8.1.1) restored onto a set-up phone used to lose the "already decided" flag, and the next start wrote it as on.
     */
    @Test fun aRestoreNeverTurnsSmartDownloadsOn(): Unit = kotlinx.coroutines.runBlocking {
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default)
        val settings = com.prism.music.data.prefs.SettingsRepository(app, scope)
        try {
            settings.editNow { it[androidx.datastore.preferences.core.booleanPreferencesKey("onboarded")] = true }
            settings.fromBackup(mapOf("onboarded" to "b:true", "pure_black" to "b:true"), settings = true, accounts = false)
            // The next start's one-time rule for people who used the old default.
            settings.editNow { com.prism.music.data.prefs.SettingsRepository.keepSmartDownloads(it) }
            assertEquals(null, settings.forBackup(settings = true, accounts = false)["smart_downloads"])
            assertFalse(settings.smartDownloadsChosen())
        } finally { settings.editNow { it.clear() } }
    }
}
