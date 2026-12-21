package desktop.player

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * B26's decoders against FFmpeg's own encodes of made-up tones (left a steady tone, right a chirp, so the two sides
 * can't be swapped or mixed unseen): FLAC and ALAC give back the WAV's samples exactly, 16- and 24-bit, 44.1 and
 * 96 kHz; Ogg Vorbis and Opus are the song's exact length and sound like it; every format seeks to the very sample.
 * Nothing here plays sound.
 */
class LosslessDecoderTest {
    private val stereo = "0.5*sin(2*PI*440*t)|0.4*sin(2*PI*(200*t+2.5*t*t))"

    private fun src(rate: Int, seconds: Int = 6) = arrayOf("-f", "lavfi", "-i", "aevalsrc='$stereo':s=$rate:d=$seconds")

    private fun wav16() = TestMedia.file("tone16.wav", *src(44100), "-c:a", "pcm_s16le")
    private fun flac16() = TestMedia.file("tone16.flac", *src(44100), "-c:a", "flac", "-sample_fmt", "s16")
    private fun wav24() = TestMedia.file("tone24_96k.wav", *src(96000), "-c:a", "pcm_s24le")
    private fun flac24() = TestMedia.file("tone24_96k.flac", *src(96000), "-c:a", "flac", "-sample_fmt", "s32", "-bits_per_raw_sample", "24")
    private fun alac16() = TestMedia.file("tone16_alac.m4a", *src(44100), "-c:a", "alac", "-sample_fmt", "s16p")
    private fun alac24() = TestMedia.file("tone24_alac.m4a", *src(96000), "-c:a", "alac", "-sample_fmt", "s32p", "-bits_per_raw_sample", "24")
    private fun vorbis() = TestMedia.file("tone.ogg", *src(44100), "-c:a", "libvorbis", "-q:a", "5")
    private fun opus() = TestMedia.file("tone.opus", *src(48000), "-c:a", "libopus", "-b:a", "128k")
    private fun wavFloat() = TestMedia.file("tone_f32.wav", *src(44100), "-c:a", "pcm_f32le")
    private fun monoFlac() = TestMedia.file("mono.flac", "-f", "lavfi", "-i", "aevalsrc='0.5*sin(2*PI*330*t)':s=44100:d=3", "-c:a", "flac")

    private fun open(f: File): Decoder = Decoders.open(FileSource(f))

    /** Everything, checking each chunk starts where the last ended. */
    private fun decodeAll(d: Decoder): FloatArray {
        val out = ArrayList<FloatArray>()
        var next = -1L
        while (true) {
            val c = d.read() ?: break
            if (next >= 0) assertEquals("chunks join", next, c.startFrame)
            next = c.startFrame + c.frames
            out += c.data.copyOf(c.frames * 2)
        }
        d.close()
        return out.fold(FloatArray(0)) { a, b -> a + b }
    }

    private fun rms(a: FloatArray, ch: Int): Double {
        var s = 0.0; var n = 0
        var i = ch
        while (i < a.size) { s += a[i] * a[i]; n++; i += 2 }
        return sqrt(s / n)
    }

    @Test fun flacIsTheWavsSamplesExactly() {
        val ref = decodeAll(open(wav16()))
        val d = open(flac16())
        assertTrue(d is FlacDecoder)
        assertEquals(6 * 44100L, d.durationFrames)
        assertEquals("flac 16-bit 44.1 kHz", Decoders.describe(d))
        assertArrayEquals(ref, decodeAll(d), 0f)
    }

    @Test fun hiResFlacIs24BitAt96kHzAndExact() {
        val ref = decodeAll(open(wav24()))
        val d = open(flac24())
        assertEquals(96000, d.sampleRate)
        assertEquals("flac 24-bit 96 kHz", Decoders.describe(d))
        assertArrayEquals(ref, decodeAll(d), 0f)
    }

    @Test fun appleLosslessIsTheWavsSamplesExactly() {
        val d16 = open(alac16())
        assertTrue(d16 is AlacFileDecoder)
        assertEquals(6 * 44100L, d16.durationFrames)
        assertArrayEquals(decodeAll(open(wav16())), decodeAll(d16), 0f)
        val d24 = open(alac24())
        assertEquals("alac 24-bit 96 kHz", Decoders.describe(d24))
        assertArrayEquals(decodeAll(open(wav24())), decodeAll(d24), 0f)
    }

    @Test fun aFloatWavIsReadAsFloats() {
        val ref = decodeAll(open(wav16()))
        val f = decodeAll(open(wavFloat()))
        assertEquals(ref.size, f.size)
        for (i in ref.indices step 97) assertEquals(ref[i], f[i], 1f / 16384)
    }

    @Test fun aMonoFileIsHeardOnBothSides() {
        val a = decodeAll(open(monoFlac()))
        assertEquals(3 * 44100 * 2, a.size)
        for (i in a.indices step 2) assertEquals(a[i], a[i + 1], 0f)
    }

    @Test fun vorbisIsTheSongsLengthAndSoundsLikeIt() {
        val d = open(vorbis())
        assertTrue(d is OggDecoder)
        assertEquals("vorbis", d.codec)
        assertEquals(6 * 44100L, d.durationFrames)
        val a = decodeAll(d)
        assertEquals(6 * 44100 * 2, a.size)
        assertEquals(0.5 / sqrt(2.0), rms(a, 0), 0.01)
        assertEquals(0.4 / sqrt(2.0), rms(a, 1), 0.01)
    }

    @Test fun opusInOggIsTheSongsLengthWithItsPreSkipDropped() {
        val d = open(opus())
        assertEquals("opus", d.codec)
        assertEquals(6 * 48000L, d.durationFrames)
        val a = decodeAll(d)
        assertEquals(6 * 48000 * 2, a.size)
        assertEquals(0.5 / sqrt(2.0), rms(a, 0), 0.01)
    }

    /** Seeking to [at] gives, from its first sample, what decoding the whole file gives there. */
    private fun seeksExactly(f: File, at: Long, tolerance: Float) {
        val whole = decodeAll(open(f))
        val d = open(f)
        d.seek(at)
        val c = d.read()!!
        assertEquals("the first chunk starts at the target", at, c.startFrame)
        val n = minOf(c.frames, 2000)
        var worst = 0f
        for (i in 0 until n * 2) worst = maxOf(worst, abs(c.data[i] - whole[(at * 2 + i).toInt()]))
        d.close()
        assertTrue("${f.name}: off by $worst after a seek to $at", worst <= tolerance)
    }

    @Test fun everyFormatSeeksToTheSample() {
        seeksExactly(flac16(), 123_457, 0f)
        seeksExactly(flac24(), 400_001, 0f)
        seeksExactly(alac16(), 98_765, 0f)
        seeksExactly(wav24(), 300_000, 0f)
        seeksExactly(vorbis(), 150_001, 0.002f)
        seeksExactly(opus(), 200_003, 0.05f)
        // Back to the start after a seek.
        seeksExactly(flac16(), 0, 0f)
    }

    @Test fun flacWithoutASeekTableSeeksByItsFrames() {
        // The same file with its SEEKTABLE turned into PADDING: the binary search over frame headers finds the spot.
        val src = flac16().readBytes()
        var p = 4
        while (true) {
            val last = src[p].toInt() and 0x80 != 0
            val type = src[p].toInt() and 0x7F
            val len = ((src[p + 1].toInt() and 0xFF) shl 16) or ((src[p + 2].toInt() and 0xFF) shl 8) or (src[p + 3].toInt() and 0xFF)
            if (type == 3) src[p] = ((if (last) 0x80 else 0) or 1).toByte()
            p += 4 + len
            if (last) break
        }
        val f = File("build/test-media/tone16_noseektable.flac").apply { writeBytes(src) }
        seeksExactly(f, 200_000, 0f)
        seeksExactly(f, 7, 0f)
    }
}
