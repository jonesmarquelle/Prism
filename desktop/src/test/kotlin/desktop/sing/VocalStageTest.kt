package desktop.sing

import com.prism.music.playback.sing.StemStore
import desktop.sing.SingTestAudio.RATE
import desktop.sing.SingTestAudio.waitFor
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files

/**
 * Sing's step on a deck's song (the phone's VocalStemProcessor, off Media3): with the made-up song's vocals kept, the
 * voice comes out of the music once they line up (also when they were kept a little off), as much as the level says;
 * off, the sound passes through untouched.
 */
class VocalStageTest {
    private val dir: File = Files.createTempDirectory("vocal-stage").toFile()
    private val store = StemStore(dir)
    private val stages = ArrayList<VocalStage>()

    @After fun cleanUp() {
        stages.forEach { it.close() }
        dir.deleteRecursively()
    }

    private class Src(override val store: StemStore) : VocalStage.Source {
        @Volatile override var onNow = true
        @Volatile override var levelNow = 0f
    }

    /** Keeps the made-up voice as [id]'s vocals, [shift] frames later than it plays (a decode a little off). */
    private fun keepVocals(id: String, seconds: Int, shift: Int = 0) {
        val frames = seconds * RATE
        val buf = ByteBuffer.allocate(frames * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until frames) {
            val v = (SingTestAudio.voice((i - shift).toLong()) * 32767f).toInt().toShort()
            buf.putShort(v); buf.putShort(v)
        }
        store.pcm(id).writeBytes(buf.array())
        store.writeMeta(id, StemStore.Meta(RATE, frames.toLong(), complete = true, method = "FULL"))
    }

    private fun stage(src: Src) = VocalStage(src, { key -> if (key == KEY) ID else null }, RATE).also { stages += it }

    /**
     * Feeds the made-up song through [stage] from [from] for [frames] frames, in decks' blocks at ten times the pace a
     * deck plays (a deck decodes a little ahead, never minutes at once); what came out.
     */
    private fun feed(stage: VocalStage, from: Long, frames: Int): FloatArray {
        val out = FloatArray(frames * 2)
        var done = 0
        while (done < frames) {
            val n = minOf(BLOCK, frames - done)
            val block = FloatArray(n * 2)
            for (k in 0 until n) {
                val i = from + done + k
                val (l, r) = SingTestAudio.backing(i)
                block[2 * k] = SingTestAudio.voice(i) + l
                block[2 * k + 1] = SingTestAudio.voice(i) + r
            }
            stage.process(block, n, KEY, (from + done) * 1e6 / RATE)
            System.arraycopy(block, 0, out, done * 2, n * 2)
            done += n
            Thread.sleep(1)
        }
        return out
    }

    /** How much of the voice is left in [out] (song frames from [from]), against the voice itself (1: all of it). */
    private fun voiceLeft(out: FloatArray, from: Long): Double {
        var left = 0.0; var voice = 0.0
        for (k in 0 until out.size / 2) {
            val i = from + k
            val (l, _) = SingTestAudio.backing(i)
            val residual = out[2 * k] - l
            left += residual * residual
            voice += SingTestAudio.voice(i).let { it * it }
        }
        return left / voice
    }

    /** Plays the song through the stage until its vocals line up (the aligner looks four times a second). */
    private fun playUntilLinedUp(stage: VocalStage): Long {
        var at = 0L
        feed(stage, at, 3 * RATE); at += 3 * RATE
        waitFor(10_000, "the vocals to line up") {
            feed(stage, at, RATE / 10); at += RATE / 10
            Thread.sleep(40)
            stage.alignment.first == ID
        }
        return at
    }

    @Test fun onceTheVocalsLineUpTheVoiceComesOut() {
        keepVocals(ID, 30)
        val src = Src(store)
        val stage = stage(src)
        var at = playUntilLinedUp(stage)
        feed(stage, at, RATE / 2); at += RATE / 2
        val out = feed(stage, at, 2 * RATE)
        val left = voiceLeft(out, at)
        assertTrue("the voice is out (${"%.4f".format(left)} of it left)", left < 0.001)
        assertEquals(0L, stage.alignment.second)
    }

    @Test fun vocalsKeptALittleOffStillLineUp() {
        // 30 ms off: two decodes of a file can differ at the start.
        keepVocals(ID, 30, shift = 1440)
        val stage = stage(Src(store))
        var at = playUntilLinedUp(stage)
        assertEquals("found where they match", 1440L, stage.alignment.second)
        feed(stage, at, RATE / 2); at += RATE / 2
        val left = voiceLeft(feed(stage, at, 2 * RATE), at)
        assertTrue("the voice is out (${"%.4f".format(left)} of it left)", left < 0.001)
    }

    @Test fun theLevelLeavesThatMuchOfTheVoiceIn() {
        keepVocals(ID, 30)
        val src = Src(store).apply { levelNow = 0.5f }
        val stage = stage(src)
        var at = playUntilLinedUp(stage)
        feed(stage, at, RATE / 2); at += RATE / 2
        val left = voiceLeft(feed(stage, at, 2 * RATE), at)
        // Half the voice's level is a quarter of its power.
        assertTrue("half the voice is in (${"%.3f".format(left)})", left in 0.22..0.28)
    }

    @Test fun offTheSoundPassesThroughUntouched() {
        keepVocals(ID, 10)
        val src = Src(store).apply { onNow = false }
        val stage = stage(src)
        val block = FloatArray(BLOCK * 2) { ((it * 7919) % 1000) / 1000f - 0.5f }
        val copy = block.copyOf()
        stage.process(block, BLOCK, KEY, 0.0)
        assertArrayEquals(copy, block, 0f)
    }

    @Test fun aSongWithNoVocalsYetPassesThroughUntilTheyAreThere() {
        val stage = stage(Src(store))
        val out = feed(stage, 0, 2 * RATE)
        assertTrue("nothing taken out", voiceLeft(out, 0) > 0.999)
    }

    @Test fun anotherSongsKeyIsLeftAlone() {
        keepVocals(ID, 10)
        val stage = VocalStage(Src(store), { null }, RATE).also { stages += it }
        val block = FloatArray(BLOCK * 2) { 0.25f }
        stage.process(block, BLOCK, 99, 0.0)
        assertTrue(block.all { it == 0.25f })
    }

    @Test fun aNewTrackStartsWithTheVoiceInUntilItLinesUpAgain() {
        keepVocals(ID, 30)
        val stage = VocalStage(Src(store), { key -> if (key == KEY || key == AGAIN) ID else null }, RATE).also { stages += it }
        var at = playUntilLinedUp(stage)
        feed(stage, at, RATE / 2); at += RATE / 2
        assertTrue("the voice is out (${stage.gainNow})", stage.gainNow > 0.9f)
        // The same song again, as the deck's next track: nothing carried over from the last time it played.
        stage.process(FloatArray(2), 1, AGAIN, 0.0)
        assertEquals("lined up afresh", null, stage.alignment.first)
        assertTrue("the voice is back in until then (${stage.gainNow})", stage.gainNow < 0.01f)
    }

    private companion object {
        const val AGAIN = 8L
        const val KEY = 7L
        const val ID = "madeupvoc"
        const val BLOCK = 480
    }
}
