package desktop.sing

import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import desktop.player.Decoder
import desktop.player.PcmChunk
import kotlin.math.PI
import kotlin.math.sin

/**
 * Made-up songs for Sing's tests: a "voice" (a gliding tone in the voice's range, the same on both sides, as lead vocals
 * are mixed) over a "backing" (tones only on one side each, and a bass under the voice's range). No real music.
 */
object SingTestAudio {
    const val RATE = 48_000

    fun voice(i: Long): Float {
        val t = i.toDouble() / RATE
        // 440 Hz gliding ±150 Hz twice a second, in and out every 1.5 s like phrases.
        val f = 440.0 + 150.0 * sin(2 * PI * 0.5 * t)
        val phase = 2 * PI * (440.0 * t - 150.0 / (2 * PI * 0.5) * (Math.cos(2 * PI * 0.5 * t) - 1))
        val phrase = 0.5 + 0.5 * sin(2 * PI * t / 1.5)
        return (0.25 * phrase * sin(phase) + 0.0 * f).toFloat()
    }

    /** The backing's left and right: a tone only on each side, and a bass the same on both. */
    fun backing(i: Long): Pair<Float, Float> {
        val t = i.toDouble() / RATE
        val bass = 0.15 * sin(2 * PI * 70.0 * t)
        return (bass + 0.12 * sin(2 * PI * 2_000.0 * t)).toFloat() to (bass + 0.12 * sin(2 * PI * 1_500.0 * t)).toFloat()
    }

    fun song(id: String = "madeup1") = Song(id, "Made-up Song", listOf(ArtistRef("Made-up Band")), durationSec = 8)

    /** A decoder of [frames] frames of [left], [right] at [rate] (stereo), handed out [chunk] frames at a time. */
    class GenDecoder(
        private val frames: Long,
        override val sampleRate: Int = RATE,
        private val chunk: Int = 960,
        private val left: (Long) -> Float,
        private val right: (Long) -> Float,
    ) : Decoder {
        override val channels = 2
        override val durationFrames = frames
        override val codec = "test"
        private var at = 0L
        @Volatile var closed = false
        override fun seek(frame: Long) { at = frame }
        override fun read(): PcmChunk? {
            if (at >= frames) return null
            val n = minOf(chunk.toLong(), frames - at).toInt()
            val data = FloatArray(n * 2)
            for (k in 0 until n) { data[2 * k] = left(at + k); data[2 * k + 1] = right(at + k) }
            return PcmChunk(data, n, at).also { at += n }
        }
        override fun close() { closed = true }
    }

    /** The made-up song mixed: voice in the middle, backing on the sides. */
    fun mixed(frames: Long, rate: Int = RATE) = GenDecoder(
        frames, rate,
        left = { voice(it * RATE / rate) + backing(it * RATE / rate).first },
        right = { voice(it * RATE / rate) + backing(it * RATE / rate).second },
    )

    /** A mono song: the same on both sides. */
    fun mono(frames: Long) = GenDecoder(frames, left = { voice(it) + backing(it).first }, right = { voice(it) + backing(it).first })

    /** A [SongAudio] that hands out [decoder] for every song, counting fetches. */
    class FakeAudio(private val decoder: () -> Decoder) : SongAudio {
        @Volatile var fetches = 0
        @Volatile var closes = 0
        override fun fetch(song: Song, stopped: () -> Boolean): SongAudio.Fetched {
            fetches++
            return object : SongAudio.Fetched {
                override fun decoder() = this@FakeAudio.decoder()
                override fun close() { closes++ }
            }
        }
    }

    fun waitFor(timeoutMs: Long = 30_000, what: String, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMs
        while (!ok()) {
            if (System.currentTimeMillis() > end) throw AssertionError("timed out waiting for $what")
            Thread.sleep(20)
        }
    }
}
