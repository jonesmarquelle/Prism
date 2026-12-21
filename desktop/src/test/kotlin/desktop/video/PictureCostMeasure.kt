package desktop.video

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import com.prism.music.data.canvas.CanvasArtwork
import com.prism.music.data.prefs.AppSettings
import desktop.canvas.CanvasLoop
import desktop.player.FileSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import okhttp3.OkHttpClient
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.lang.management.ManagementFactory
import java.util.concurrent.TimeUnit

/**
 * What a looping canvas and a playing music video cost (B28/B29): process CPU and memory over [SECONDS] of frames at
 * the screen's pace, beside the same window showing nothing. Made-up clips at real sizes (a 720x1280 canvas, a 1080p
 * video), no network. Runs only when asked: `$env:PRISM_MEASURE = "1"` before the test run; it writes its table to
 * build/picture-cost.txt.
 */
class PictureCostMeasure {
    @get:Rule val rule = createComposeRule()
    @get:Rule val tmp = TemporaryFolder()

    private val out = File("build/picture-cost.txt")

    private fun workingSetMb(): Double {
        val pid = ProcessHandle.current().pid()
        val p = ProcessBuilder("tasklist", "/FI", "PID eq $pid", "/FO", "CSV", "/NH").redirectErrorStream(true).start()
        val line = p.inputStream.bufferedReader().readText().trim()
        p.waitFor(10, TimeUnit.SECONDS)
        val kb = line.split("\",\"").lastOrNull()?.filter { it.isDigit() }?.toLongOrNull() ?: return -1.0
        return kb / 1024.0
    }

    private fun heapMb(): Double {
        System.gc(); Thread.sleep(200)
        val r = Runtime.getRuntime()
        return (r.totalMemory() - r.freeMemory()) / 1048576.0
    }

    /** Runs [content] for [SECONDS] at ~60 frames a second; returns a line of CPU (% of one core) and memory. */
    private fun measure(name: String, content: @Composable () -> Unit): String {
        val os = ManagementFactory.getOperatingSystemMXBean() as com.sun.management.OperatingSystemMXBean
        rule.mainClock.autoAdvance = false
        rule.setContent(content)
        // Settle first (the decoder opens, the first frames come).
        val settle = System.nanoTime() + 2_000_000_000L
        while (System.nanoTime() < settle) { rule.mainClock.advanceTimeByFrame(); Thread.sleep(16) }
        val cpu0 = os.processCpuTime
        val t0 = System.nanoTime()
        val end = t0 + SECONDS * 1_000_000_000L
        var frames = 0
        while (System.nanoTime() < end) {
            val f0 = System.nanoTime()
            rule.mainClock.advanceTimeByFrame(); frames++
            val left = 16_666_667L - (System.nanoTime() - f0)
            if (left > 0) Thread.sleep(left / 1_000_000, (left % 1_000_000).toInt())
        }
        val cpu = (os.processCpuTime - cpu0).toDouble() / (System.nanoTime() - t0) * 100
        val ws = workingSetMb()
        val heap = heapMb()
        return "%-44s cpu %5.1f%% of a core   working set %6.0f MB   heap %5.0f MB   (%d frames)".format(name, cpu, ws, heap, frames)
    }

    @Test
    fun measure() {
        assumeTrue("set PRISM_MEASURE=1 to measure", System.getenv("PRISM_MEASURE") != null)
        val canvas = TestMedia.make(
            "canvas-720x1280.mp4", "-f", "lavfi", "-i", "testsrc2=size=720x1280:rate=24:duration=8",
            "-c:v", "libopenh264", "-b:v", "2500k", "-g", "48", "-pix_fmt", "yuv420p", "{out}",
        )
        val video = TestMedia.make(
            "video-1080p.mp4", "-f", "lavfi", "-i", "testsrc2=size=1920x1080:rate=30:duration=40",
            "-c:v", "libopenh264", "-b:v", "4000k", "-g", "60", "-pix_fmt", "yuv420p", "-movflags", "+faststart", "{out}",
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        fun videos(hardware: Boolean) = MusicVideos(null, { null }, OkHttpClient(), OkHttpClient(), tmp.newFolder(), scope, { AppSettings() }).also {
            it.opener = { id -> VideoSource.Reader("video $id") { FileSource(video) } }
            it.hardware = hardware
        }
        val found = MusicVideos.Found("s", "v", 0, measured = true)
        val lines = ArrayList<String>()
        lines += measure("nothing (the same window, idle)") { Box(Modifier.size(1280.dp, 720.dp)) }
        lines += measure("canvas 720x1280 24 fps in a 360x640 cover") {
            CanvasLoop(CanvasArtwork(url = canvas.absolutePath), isPlaying = true, Modifier.size(360.dp, 640.dp))
        }
        for (hw in listOf(true, false)) {
            val v = videos(hw)
            val start = System.currentTimeMillis()
            lines += measure("music video 1080p30 in the player 640x360 ${if (hw) "hw" else "sw"}") {
                MusicVideoPicture(v, found, { System.currentTimeMillis() - start }, playing = true, Modifier.size(640.dp, 360.dp))
            }
            val start2 = System.currentTimeMillis()
            lines += measure("music video 1080p30 full window 1920x1080 ${if (hw) "hw" else "sw"}") {
                MusicVideoPicture(v, found, { System.currentTimeMillis() - start2 }, playing = true, Modifier.size(1920.dp, 1080.dp))
            }
        }
        lines += measure("nothing again (memory given back)") { Box(Modifier.size(1280.dp, 720.dp)) }
        val text = "CPU % of one core (${Runtime.getRuntime().availableProcessors()} cores here), ${SECONDS}s each\n" + lines.joinToString("\n")
        out.writeText(text + "\n")
        println(text)
    }

    private companion object { const val SECONDS = 15L }
}
