package desktop.sing

import com.prism.music.playback.sing.Separation
import desktop.sing.SingTestAudio.RATE
import desktop.sing.SingTestAudio.waitFor
import desktop.test.LiveNetwork
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.experimental.categories.Category
import java.io.File
import java.lang.management.ManagementFactory
import java.nio.file.Files

/**
 * The one live check of Sing (-PliveOnly): the real model downloaded from Prism's GitHub release (checked against its
 * SHA-256), run on ONNX Runtime on this PC over a made-up minute of music, timed. It prints the speed, the processor
 * time and how soon Sing takes effect, for the report. Nothing plays.
 */
@Category(LiveNetwork::class)
class SingLiveTest {
    @Test fun theRealModelSeparatesOnThisComputer() {
        // Kept between runs in the build folder, so the 36 MB comes down once.
        val modelRoot = File(System.getProperty("prism.data") ?: "build/test-data", "sing-live").apply { mkdirs() }
        val model = SingModel(modelRoot, OkHttpClient())
        val t0 = System.nanoTime()
        assertTrue("downloaded and checked", runBlocking { model.download() })
        println("SING-LIVE model ready in ${(System.nanoTime() - t0) / 1_000_000} ms (${model.sizeOnDisk() / 1_000_000} MB on disk)")
        val dir = Files.createTempDirectory("sing-live").toFile()
        val seconds = 60
        val sing = DesktopSing(dir, SingTestAudio.FakeAudio { SingTestAudio.mixed(seconds.toLong() * RATE) }, OrtNetworks(model))
        val os = ManagementFactory.getOperatingSystemMXBean() as com.sun.management.OperatingSystemMXBean
        try {
            val song = SingTestAudio.song("madeuplive")
            val cpu0 = os.processCpuTime
            val start = System.nanoTime()
            sing.setOn(true)
            sing.prepare(listOf(song))
            waitFor(60_000, "the quick stand-in") { sing.quickStore.complete(song.id) }
            val quickMs = (System.nanoTime() - start) / 1_000_000
            waitFor(120_000, "the first chunk of the song's own vocals") { sing.store.progress(song.id) > 0f || sing.store.complete(song.id) }
            val firstOwnMs = (System.nanoTime() - start) / 1_000_000
            waitFor(600_000, "the song's own vocals") { sing.store.complete(song.id) }
            val wallMs = (System.nanoTime() - start) / 1_000_000
            val cpuMs = (os.processCpuTime - cpu0) / 1_000_000
            val meta = sing.store.meta(song.id)!!
            val (full, light) = sing.pace()
            println(
                "SING-LIVE ${Runtime.getRuntime().availableProcessors()} cores; ${seconds}s song: quick stand-in after $quickMs ms, " +
                    "first own vocals after $firstOwnMs ms, all own vocals after $wallMs ms (${"%.1f".format(seconds * 1000.0 / wallMs)}x real time), " +
                    "way ${meta.method}; processor time $cpuMs ms (${"%.0f".format(cpuMs * 100.0 / wallMs)}% of one core while separating); " +
                    "pace full=${full?.let { "%.1f".format(it) }} light=${light?.let { "%.1f".format(it) }} s/s",
            )
            assertTrue("the network way ran: ${meta.method}", meta.method == Separation.FULL.name || meta.method == Separation.LIGHT.name)
            // What the networks kept follows the made-up voice (it's a tone, not a singer, so only loosely).
            val n = 4 * RATE
            val out = FloatArray(n * 2)
            sing.store.reader(song.id)!!.use { it.read(20L * RATE, n, out) }
            var energy = 0.0
            for (v in out) energy += v * v
            assertTrue("vocals were written", energy > 0)

            // The step on the player's sound with those vocals, fed at the pace a deck plays (10 ms blocks): how soon
            // the voice is out once the music starts, and the step's own processor time per second of song.
            val stage = VocalStage(sing, { if (it == 1L) song.id else null }, RATE)
            val block = FloatArray(480 * 2)
            val wall0 = System.nanoTime()
            var busyNs = 0L
            var at = 0L
            var outAt = -1L
            while (at < 30L * RATE) {
                for (k in 0 until 480) {
                    val v = SingTestAudio.voice(at + k); val (l, r) = SingTestAudio.backing(at + k)
                    block[2 * k] = v + l; block[2 * k + 1] = v + r
                }
                val b0 = System.nanoTime()
                stage.process(block, 480, 1L, at * 1e6 / RATE)
                busyNs += System.nanoTime() - b0
                at += 480
                if (outAt < 0 && stage.gainNow >= 0.99f) outAt = at
                val due = wall0 + at * 1_000_000_000L / RATE
                val wait = due - System.nanoTime()
                if (wait > 0) Thread.sleep(wait / 1_000_000, (wait % 1_000_000).toInt())
            }
            val stageMs = busyNs / 1_000_000.0
            println("SING-LIVE the voice is out ${outAt * 1000 / RATE} ms of song after the step starts (alignment)")
            println("SING-LIVE the vocal step: ${"%.1f".format(stageMs)} ms for 30 s of song (${"%.2f".format(stageMs / 300.0)}% of one core)")
            stage.close()
        } finally {
            sing.close()
            dir.deleteRecursively()
        }
    }
}
