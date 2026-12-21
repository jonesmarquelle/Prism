package com.prism.music

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.AddToQueue
import com.prism.music.playback.PlaybackServices
import com.prism.music.playback.QueueKind
import com.prism.music.playback.QueueSource
import com.prism.music.ui.screens.Crossfade
import com.prism.music.ui.screens.SoundChoices
import com.prism.music.ui.screens.VideoPolicy
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * C45 (release check, 1.8.8.5): the risky settings in pairs. Every pair of values of Crossfade (off / automatic / fixed /
 * Automix), Blend when I skip (on / off), Canvas (off / default / full screen), Performance mode (on / off), Add to queue
 * (at the end / next, in order) and music videos (played / songs instead) appears in at least one of the combinations
 * below. Each runs one short journey on six tones written here as songs on the phone (no network): play, add two songs
 * to the queue (their places checked), the full player with its lyrics, queue and ⋯ sheet, a skip (blended or not), a
 * song ending by itself, a seek into a blend; after each step the song playing, the title shown and the position are
 * checked, and one player is left at full volume. One log line per combination, tag "Pairwise".
 * Written for the release check (C45).
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@RunWith(AndroidJUnit4::class)
class PairwiseSettingsAppTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val c get() = Fixture.container
    private val tones = ArrayList<android.net.Uri>()

    data class Combo(val crossfade: Crossfade, val skipBlend: Boolean, val canvas: Int, val perf: Boolean, val add: AddToQueue, val videos: Boolean)

    @After fun cleanUp() {
        runCatching { instrumentation.runOnMainSync { c.player.stop() } }
        tones.forEach { runCatching { Fixture.context.contentResolver.delete(it, null, null) } }
    }

    private fun <T> waitFor(ms: Long, what: () -> T?): T? {
        val until = SystemClock.elapsedRealtime() + ms
        while (SystemClock.elapsedRealtime() < until) { what()?.let { return it }; Thread.sleep(50) }
        return null
    }
    private fun <T> onMain(read: () -> T): T { var out: T? = null; instrumentation.runOnMainSync { out = read() }; @Suppress("UNCHECKED_CAST") return out as T }

    /** Greedy covering array: every pair of values of any two settings in some combination; the same rows on every run. */
    private fun combos(): List<Combo> {
        val levels = listOf(4, 2, 3, 2, 2, 2)
        val all = ArrayList<IntArray>()
        fun gen(i: Int, cur: IntArray) { if (i == levels.size) { all += cur.copyOf(); return }; for (v in 0 until levels[i]) { cur[i] = v; gen(i + 1, cur) } }
        gen(0, IntArray(levels.size))
        val missing = HashSet<List<Int>>()
        for (a in levels.indices) for (b in a + 1 until levels.size) for (x in 0 until levels[a]) for (y in 0 until levels[b]) missing += listOf(a, x, b, y)
        fun pairs(r: IntArray) = buildList { for (a in levels.indices) for (b in a + 1 until levels.size) add(listOf(a, r[a], b, r[b])) }
        val rows = ArrayList<IntArray>()
        while (missing.isNotEmpty()) {
            val best = all.maxBy { r -> pairs(r).count { it in missing } }
            rows += best; missing -= pairs(best).toSet()
        }
        return rows.map { r ->
            Combo(Crossfade.entries[r[0]], r[1] == 0, r[2], r[3] == 1, AddToQueue.entries[r[4]], r[5] == 0)
        }
    }

    private fun apply(k: Combo) = runBlocking {
        val s = c.settings
        SoundChoices.setCrossfade(s, k.crossfade)
        if (k.crossfade == Crossfade.FIXED) s.setMixSeconds(8)
        s.setSkipBlend(k.skipBlend)
        s.setCanvasEnabled(k.canvas > 0)
        s.setCanvasFillsBackground(k.canvas == 2)
        s.setPerformanceMode(k.perf)
        s.setAddToQueue(k.add)
        SoundChoices.setVideoPolicy(s, if (k.videos) VideoPolicy.PLAY else VideoPolicy.EVERYWHERE)
        s.setAutoplay(false)
        // Performance mode pauses Canvas by design (AppSettings.effective, #614), so with it on Canvas reads as off.
        val canvasShown = k.canvas > 0 && !k.perf
        withTimeout(10_000) {
            while (s.current.let {
                    SoundChoices.crossfade(it) != k.crossfade || it.sound.skipBlend != k.skipBlend || it.behavior.canvas.enabled != canvasShown ||
                        (canvasShown && it.behavior.canvas.fillsBackground != (k.canvas == 2)) || it.performanceMode != k.perf || it.behavior.addToQueue != k.add ||
                        (SoundChoices.videoPolicy(it) == VideoPolicy.PLAY) != k.videos || it.autoplay
                }) delay(20)
        }
    }

    private fun openPlayer() {
        Fixture.context.startActivity(
            android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("prism://player"))
                .setClass(Fixture.context, PrismActivity::class.java)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP),
        )
        Thread.sleep(2_500)
    }

    /** The song playing everywhere at once: the connection, the main player, and its title on screen. */
    private fun assertOn(what: String, song: Song, device: UiDevice) {
        val exo = PlaybackServices.playerForTest ?: error("no player")
        val skip = PlaybackServices.skipFadeForTest
        // 1.8.9: the rules end every blend by their limit (12.5 s), and an ending near it can start at 12 s and take up to
        // 350 ms: waiting only 12 s counted right endings as failures (a clean in-step hand-over at 12.011 s on mid).
        val limit = com.prism.music.playback.SkipFadeRules.LIMIT_MS
        assertTrue("$what: still blending past the ${limit / 1000.0} s limit", waitFor(limit + 500) { onMain { skip?.active != true }.takeIf { it } } == true)
        assertEquals("$what: the song Prism says", song.id, onMain { c.player.currentSong.value?.id })
        assertEquals("$what: the song the player has", song.id, onMain { exo.currentMediaItem?.mediaId })
        assertEquals("$what: one player at full volume", 1f, onMain { exo.volume })
        assertTrue("$what: no second player left", onMain { skip?.headAlive != true })
        assertTrue("$what: title '${song.title}' on screen", device.wait(androidx.test.uiautomator.Until.hasObject(By.textContains(song.title)), 6_000))
    }

    private fun position() = onMain { c.player.position }
    private fun tapIfThere(device: UiDevice, desc: String): Boolean {
        val o = device.findObject(By.desc(desc)) ?: return false
        o.click(); Thread.sleep(1_500); device.pressBack(); Thread.sleep(1_000); return true
    }

    @Test fun everyPairOfRiskySettingsPlaysRight() {
        Fixture.ready()
        val perm = if (android.os.Build.VERSION.SDK_INT >= 33) android.Manifest.permission.READ_MEDIA_AUDIO else android.Manifest.permission.READ_EXTERNAL_STORAGE
        instrumentation.uiAutomation.grantRuntimePermission(Fixture.context.packageName, perm)
        val names = (1..6).map { "Pairwise tone $it" }
        names.forEachIndexed { i, n -> tones += Fixture.tone(n, 30, hz = 220.0 + 40 * i, rate = 22_050) }
        Fixture.launch()
        runBlocking { c.localMusic.scan() }
        val songs = names.map { n -> c.localMusic.tracks.value.first { it.song.title == n }.song }
        val device = UiDevice.getInstance(instrumentation)
        val rows = combos()
        android.util.Log.i(TAG, "${rows.size} combinations")
        val problems = ArrayList<String>()
        rows.forEachIndexed { i, k ->
            val label = "#${i + 1} $k"
            try {
                apply(k)
                instrumentation.runOnMainSync { c.player.playQueue(songs.take(3), 0, QueueSource(QueueKind.OTHER, "Pairwise test")) }
                assertTrue("$label: plays", waitFor(20_000) { (onMain { c.player.currentSong.value?.id } == songs[0].id && position() > 1_000).takeIf { it } } == true)
                // Two songs added to the queue: at its end, or next in the order added.
                instrumentation.runOnMainSync { c.player.addToQueue(listOf(songs[3], songs[4]), null) }
                val wanted = if (k.add == AddToQueue.AT_THE_END) listOf(0, 1, 2, 3, 4) else listOf(0, 3, 4, 1, 2)
                assertTrue("$label: queue order ${wanted.map { it + 1 }}", waitFor(5_000) {
                    (onMain { c.player.queue.value.map { e -> songs.indexOfFirst { it.id == e.song.id } } } == wanted).takeIf { it }
                } == true)
                val order = wanted.map { songs[it] }
                openPlayer()
                assertOn("$label start", order[0], device)
                // The player's lyrics, queue and ⋯ sheet, each opened and closed.
                val opened = listOf("Lyrics", "Up next", "Song options").filter { tapIfThere(device, it) }
                // A skip: blended or not, it lands on the next song from its start.
                instrumentation.runOnMainSync { c.player.next() }
                assertOn("$label skip", order[1], device)
                assertTrue("$label skip: position from the start (${position()} ms)", position() < 12_000)
                // A song ending by itself (crossfaded or not).
                instrumentation.runOnMainSync { c.player.seekTo(24_000) }
                assertTrue("$label: the song ends by itself", waitFor(25_000) { (onMain { c.player.currentSong.value?.id } == order[2].id).takeIf { it } } == true)
                assertOn("$label end", order[2], device)
                // A seek into the blend near the end: the song shown is the one whose time it is.
                instrumentation.runOnMainSync { c.player.seekTo(26_000) }
                Thread.sleep(2_500)
                instrumentation.runOnMainSync { c.player.seekTo(10_000) }
                Thread.sleep(1_500)
                val shown = onMain { c.player.currentSong.value }!!
                assertTrue("$label seek into blend: on ${shown.title}", shown.id == order[2].id || shown.id == order[3].id)
                assertOn("$label seek", shown, device)
                val p = position()
                assertTrue("$label seek: position $p ms, 10 s wanted", p in 9_000L..16_000L)
                Fixture.screenshot("pairwise-${i + 1}")
                android.util.Log.i(TAG, "$label: pass (opened: ${opened.joinToString()}; seek landed on ${shown.title} at $p ms)")
            } catch (e: Throwable) {
                problems += "$label: ${e.message}"
                android.util.Log.e(TAG, "$label: FAIL ${e.message}")
                runCatching { Fixture.screenshot("pairwise-${i + 1}-fail") }
            } finally {
                runCatching { instrumentation.runOnMainSync { c.player.stop() } }
                device.pressHome(); Thread.sleep(800)
            }
        }
        assertTrue("${problems.size} of ${rows.size} combinations failed:\n" + problems.joinToString("\n"), problems.isEmpty())
    }

    companion object { private const val TAG = "Pairwise" }
}
