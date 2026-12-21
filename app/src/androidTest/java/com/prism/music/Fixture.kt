package com.prism.music

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/**
 * The fixed starting point of an in-app test. The orchestrator clears Prism's data before each test, so every test
 * starts from a fresh install; [ready] then puts Prism where a listener who has set it up would be (welcome screen and
 * tour done, the one-time offers already answered), and [launch] opens it.
 */
object Fixture {
    val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext
    val container: AppContainer get() = context.container

    /** Prism as set up: past the welcome screen and the tour, with nothing offered on the way in. */
    fun ready() = runBlocking {
        container.settings.editNow {
            it[booleanPreferencesKey("onboarded")] = true
            it[booleanPreferencesKey("performance_offered")] = true
            // 1.8.6: "Use music videos?" answered (no), so the player doesn't ask in the middle of a test.
            it[booleanPreferencesKey("canvas_use_videos")] = false
            // A new install's own defaults (owner, 2026-11-13) pinned to how Prism came before, so a test that walks
            // through the welcome after this (setOnboarded) sees what the suite was written against. Only where the test
            // hasn't set it already: a test that switched the cover's flight on before this had it switched off again.
            for (name in com.prism.music.data.prefs.NewInstall.on + com.prism.music.data.prefs.NewInstall.motion) {
                booleanPreferencesKey(name).let { k -> if (it[k] == null) it[k] = false }
            }
            // A TV's welcome (1.8.0) seen too: tests start where a listener's day does.
            it[booleanPreferencesKey("tv_welcomed")] = true
        }
        com.prism.music.ui.tour.Tour.markSeen(context)
        // 1.8.8: First steps done too, so no test meets the coach unless it asks for it (FirstStepsAppTest).
        com.prism.music.ui.tour.FirstSteps.markDone(context)
        // Holiday Mode (1.8.0) asked already, around whatever year the test's clock says.
        val year = com.prism.music.data.looks.Seasons.today().year
        val seasons = (year - 1..year + 1).flatMap { y -> com.prism.music.data.looks.Season.entries.map { "${it.name}:$y" } }.toSet()
        context.getSharedPreferences("prompts", Context.MODE_PRIVATE).edit().putBoolean("notifications_asked", true)
            .putStringSet("season_asked", seasons).commit()
        // Holiday mixes (1.8.0) out of season unless a test picks a date: in November or December their row leads
        // Home (phone and TV), which isn't what tests about other rows expect. A test that wants them sets it after.
        if (container.seasonal.clock == null) {
            val zone = java.time.ZoneId.systemDefault()
            container.seasonal.clock = java.time.Clock.fixed(java.time.LocalDateTime.of(2026, 7, 10, 12, 0).atZone(zone).toInstant(), zone)
        }
        // The settings Prism reads at start are its live copy of the store: wait until it has them.
        withTimeout(10_000) { while (!container.settings.current.onboarded) kotlinx.coroutines.delay(20) }
    }

    /** Songs that exist only in tests (ids no service knows), with a length and an artist like real ones. */
    fun songs(n: Int, prefix: String = "Test song") = (1..n).map { i ->
        com.prism.music.data.model.Song(
            id = "tst${i.toString().padStart(8, '0')}", title = "$prefix $i",
            artists = listOf(com.prism.music.data.model.ArtistRef("Test Artist", null)), durationSec = 180 + i,
        )
    }

    /** A Prism playlist (no account needed) holding [songs]; its id. */
    fun prismPlaylist(title: String, songs: List<com.prism.music.data.model.Song>): String = container.prismLibrary.create(title, songs)

    /**
     * [songs] as finished downloads, written into Media3's download index before Prism's downloads start (call it
     * before [launch]): pages and Downloads show them as downloaded, with no file behind them.
     *
     * 1.9.0 check: Prism's download list may have been read already when this runs. The playback service reads it as it
     * starts (I203, PlaybackService's `c.downloads.downloads.collect`), and Android can start that service before the
     * test does: after a test that used airplane mode, Bluetooth comes back on and its media browser (AVRCP) binds to
     * every music app's service, Prism's too, in the next test's fresh process. A list read before the write never sees
     * it (OfflineArtistAppTest failed every time on the mid emulator), so the list is told of each one here, as Media3's
     * download manager tells it of a change, until it counts them.
     */
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    fun downloaded(songs: List<com.prism.music.data.model.Song>) {
        val index = androidx.media3.exoplayer.offline.DefaultDownloadIndex(container.databaseProvider)
        val now = System.currentTimeMillis()
        val written = songs.map { s ->
            val request = androidx.media3.exoplayer.offline.DownloadRequest.Builder(s.id, android.net.Uri.parse("prism://audio/${s.id}"))
                .setCustomCacheKey(s.id)
                .setData(com.prism.music.data.innertube.InnerTube.json.encodeToString(com.prism.music.data.model.Song.serializer(), s).toByteArray())
                .build()
            androidx.media3.exoplayer.offline.Download(
                request, androidx.media3.exoplayer.offline.Download.STATE_COMPLETED, now, now, 3_000_000L,
                androidx.media3.exoplayer.offline.Download.STOP_REASON_NONE, androidx.media3.exoplayer.offline.Download.FAILURE_REASON_NONE,
            ).also { index.putDownload(it) }
        }
        tellStartedDownloads(written)
    }

    /**
     * When Prism's download list already exists ([AppContainer.downloads] made), it hears of [written] through its own
     * download-manager listener, again until it counts every one: a first read of the index still under way when the
     * index was written can put back the list it read. Checked on the main thread, where the playback service makes it,
     * so a list being made there is either made (and told) or made after the write (and reads it).
     */
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun tellStartedDownloads(written: List<androidx.media3.exoplayer.offline.Download>) {
        val made = AppContainer::class.java.getDeclaredField("downloads\$delegate").apply { isAccessible = true }.get(container) as Lazy<*>
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        var started = false
        instrumentation.runOnMainSync { started = made.isInitialized() }
        if (!started) return
        val manager = container.downloads.manager
        // Media3 keeps its listeners private; a Media3 update that renames the field fails here, loudly.
        @Suppress("UNCHECKED_CAST")
        val listeners = androidx.media3.exoplayer.offline.DownloadManager::class.java.getDeclaredField("listeners")
            .apply { isAccessible = true }.get(manager) as Collection<androidx.media3.exoplayer.offline.DownloadManager.Listener>
        val end = System.currentTimeMillis() + 10_000
        while (true) {
            instrumentation.runOnMainSync { for (l in listeners) for (d in written) l.onDownloadChanged(manager, d, null) }
            if (written.all { container.downloads.isDownloaded(it.request.id) }) return
            check(System.currentTimeMillis() < end) { "Prism's download list never counted ${written.map { it.request.id }}" }
            Thread.sleep(100)
        }
    }

    /**
     * Grants a runtime [permission] to Prism: [android.app.UiAutomation.grantRuntimePermission] on API 29+, and
     * `pm grant` through UiAutomation on API 28 and below (API 26–27 lack `grantRuntimePermission`).
     */
    fun grantPermission(permission: String) {
        val ui = InstrumentationRegistry.getInstrumentation().uiAutomation
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            ui.grantRuntimePermission(context.packageName, permission)
        } else {
            ui.executeShellCommand("pm grant ${context.packageName} $permission")
                .use { java.io.FileInputStream(it.fileDescriptor).readBytes() }
        }
    }

    /**
     * The screen as it is, to /sdcard/prism-tests/<name>.png (outside Prism's data, which the next test clears), for
     * a failure's report and the release check's screenshot tours.
     */
    fun screenshot(name: String) {
        val ui = InstrumentationRegistry.getInstrumentation().uiAutomation
        ui.executeShellCommand("mkdir -p /sdcard/prism-tests").close()
        ui.executeShellCommand("screencap -p /sdcard/prism-tests/$name.png").use { java.io.FileInputStream(it.fileDescriptor).readBytes() }
    }

    /**
     * A silent WAV of [seconds] in Music/, as a music file the phone's media store lists under [title]. Android 10+
     * through the store itself; Android 9 has no RELATIVE_PATH, so the file is written there (the storage permission
     * Prism declares up to 9) and the media scanner lists it, its title from the file's name. Delete it with its uri.
     * [hz] above 0 makes it a sine at that pitch (at a third of full scale), [rate] Hz with [channels] channels.
     */
    fun tone(title: String, seconds: Int = 25, hz: Double = 0.0, rate: Int = 8_000, channels: Int = 1): android.net.Uri {
        val samples = rate * seconds
        val bytes = samples * channels * 2
        val data = java.io.ByteArrayOutputStream(bytes + 44)
        fun le32(v: Int) = data.write(byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte()))
        fun le16(v: Int) = data.write(byteArrayOf(v.toByte(), (v shr 8).toByte()))
        data.write("RIFF".toByteArray()); le32(36 + bytes); data.write("WAVEfmt ".toByteArray())
        le32(16); le16(1); le16(channels); le32(rate); le32(rate * channels * 2); le16(channels * 2); le16(16)
        data.write("data".toByteArray()); le32(bytes)
        val pcm = ByteArray(bytes)
        if (hz > 0) for (i in 0 until samples) {
            val v = (kotlin.math.sin(2 * Math.PI * hz * i / rate) * 32767 / 3).toInt()
            for (ch in 0 until channels) {
                val at = (i * channels + ch) * 2
                pcm[at] = v.toByte(); pcm[at + 1] = (v shr 8).toByte()
            }
        }
        data.write(pcm)
        if (android.os.Build.VERSION.SDK_INT < 29) {
            grantPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
            @Suppress("DEPRECATION")
            val dir = android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_MUSIC).apply { mkdirs() }
            val file = java.io.File(dir, "$title.wav").apply { writeBytes(data.toByteArray()) }
            val found = java.util.concurrent.LinkedBlockingQueue<android.net.Uri>()
            android.media.MediaScannerConnection.scanFile(context, arrayOf(file.path), arrayOf("audio/wav")) { _, uri -> uri?.let { found.put(it) } }
            return found.poll(20, java.util.concurrent.TimeUnit.SECONDS) ?: error("the media scanner didn't list $file")
        }
        val resolver = context.contentResolver
        val values = android.content.ContentValues().apply {
            put(android.provider.MediaStore.Audio.Media.DISPLAY_NAME, "$title.wav")
            put(android.provider.MediaStore.Audio.Media.TITLE, title)
            put(android.provider.MediaStore.Audio.Media.MIME_TYPE, "audio/wav")
            put(android.provider.MediaStore.Audio.Media.RELATIVE_PATH, "Music/")
            put(android.provider.MediaStore.Audio.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(android.provider.MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values)!!
        resolver.openOutputStream(uri)!!.use { it.write(data.toByteArray()) }
        resolver.update(uri, android.content.ContentValues().apply { put(android.provider.MediaStore.Audio.Media.IS_PENDING, 0) }, null, null)
        return uri
    }

    /** Opens Prism as its launcher icon does. */
    fun launch(): ActivityScenario<PrismActivity> = ActivityScenario.launch(PrismActivity::class.java)
}
