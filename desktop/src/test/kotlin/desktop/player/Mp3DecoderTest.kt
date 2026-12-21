package desktop.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Podcasts' MP3 (JLayer behind [Mp3Decoder]): the right sound, the right length, seeks near the time asked for. */
class Mp3DecoderTest {
    private val files = listOf("cbr" to TestMedia::chirpMp3, "vbr" to TestMedia::chirpMp3Vbr, "mono 22 kHz" to TestMedia::chirpMp3Mono)

    /** LAME's own delay at the start (576 + 529 frames); not cut, so the sound comes that late. */
    private fun lameDelaySec(rate: Int) = 1105.0 / rate

    @Test fun anMp3IsToldApartByItsFirstBytes() {
        for ((name, f) in files) FileSource(f()).use { src -> assertEquals(name, Decoders.Container.MP3, Decoders.containerOf(null, src)) }
        FileSource(TestMedia.chirpPlain()).use { assertEquals(Decoders.Container.MP4, Decoders.containerOf(null, it)) }
        FileSource(TestMedia.chirpWebm()).use { assertEquals(Decoders.Container.WEBM, Decoders.containerOf(null, it)) }
    }

    @Test fun itKnowsItsLengthRateAndChannels() {
        for ((name, f) in files) TestMedia.open(f()).use { d ->
            assertEquals(name, "mp3", d.codec)
            assertEquals("$name's length", TestMedia.CHIRP_SECONDS.toDouble(), d.durationUs / 1e6, 0.1)
        }
        TestMedia.open(TestMedia.chirpMp3()).use { assertEquals(44100, it.sampleRate); assertEquals(2, it.channels) }
        TestMedia.open(TestMedia.chirpMp3Mono()).use { assertEquals(22050, it.sampleRate); assertEquals(1, it.channels) }
    }

    @Test fun itDecodesTheRightSoundAtTheRightTime() {
        for ((name, f) in files) TestMedia.open(f()).use { d ->
            val (pcm, first) = TestMedia.decodeAll(d)
            assertEquals(0L, first)
            val probe = ChirpProbe(d.sampleRate).apply { feed(pcm, pcm.size / 2, -lameDelaySec(d.sampleRate)) }
            // The first quarter second is mostly the encoder's delay (too little sound to time): from the next on.
            val off = probe.errors.drop(1).max()
            assertTrue("$name: $off s off", off < 0.01)
            // Nearly all of it (the end padding may add a frame).
            assertEquals(name, TestMedia.CHIRP_SECONDS.toDouble(), pcm.size / 2.0 / d.sampleRate, 0.1)
        }
    }

    @Test fun aSeekLandsNearTheTimeAskedFor() {
        for ((name, f) in files) TestMedia.open(f()).use { d ->
            for (sec in listOf(12.0, 3.5, 17.25)) {
                val target = (sec * d.sampleRate).toLong()
                d.seek(target)
                val c = d.read()!!
                assertEquals("$name: seek to $sec s says", target, c.startFrame)
                val b = FloatArrayBuilder().apply { add(c.data, c.frames * 2) }
                while (b.size < 2 * 2 * d.sampleRate) { val n = d.read() ?: break; b.add(n.data, n.frames * 2) }
                val probe = ChirpProbe(d.sampleRate).apply { feed(b.toArray(), b.size / 2, sec - lameDelaySec(d.sampleRate)) }
                // CBR within a few frames (the next frame's sync after the byte); VBR as near as its Xing table goes (1 % steps, each a 256th of the file: the
                // phone's ExoPlayer seeks VBR MP3 the same way).
                val within = if (name == "vbr") 0.4 else 0.1
                assertTrue("$name: after a seek to $sec s the sound is ${probe.maxError()} s off", probe.maxError() < within)
            }
        }
    }

    @Test fun backToTheStartPlaysFromTheTop() {
        TestMedia.open(TestMedia.chirpMp3()).use { d ->
            d.seek((10.0 * d.sampleRate).toLong()); d.read()
            d.seek(0)
            assertEquals(0L, d.read()!!.startFrame)
        }
    }

    @Test fun midStreamIoErrorPropagatesInsteadOfLookingLikeEof() {
        val bytes = TestMedia.chirpMp3().readBytes()
        val cutAt = (bytes.size / 3).coerceAtLeast(4096)
        val failing = object : ByteSource {
            override val length = bytes.size.toLong()
            override fun read(pos: Long, dst: ByteArray, off: Int, len: Int): Int {
                if (pos >= cutAt) throw java.io.IOException("simulated network drop")
                val n = minOf(len.toLong(), cutAt - pos).toInt()
                System.arraycopy(bytes, pos.toInt(), dst, off, n)
                return n
            }
            override fun close() {}
        }
        var sawIo = false
        Mp3Decoder(failing).use { d ->
            try {
                while (d.read() != null) {}
            } catch (_: java.io.IOException) {
                sawIo = true
            }
        }
        assertTrue("mid-stream IOException must propagate instead of returning EOF", sawIo)
    }
}
