package desktop.connect

import com.prism.music.connect.PcmFrames
import com.prism.music.data.model.Song
import desktop.player.Track
import desktop.player.TrackOpener
import java.util.concurrent.atomic.AtomicLong

/**
 * The desktop door casting takes its sound through: a song decoded on this computer as 16-bit stereo PCM, which every
 * speaker and TV plays (the phone's CastDecoder). It opens songs the player's way ([TrackOpener]), with decoders of its
 * own, so the player's internals are never touched.
 */
interface CastAudio {
    /** A song's sample rate and length in frames. Blocking (it opens the stream). */
    data class Probe(val rate: Int, val frames: Long)

    fun probe(song: Song): Probe

    /** [song] decoded from frame [frame] on, at [rate]. Blocking. */
    fun from(song: Song, frame: Long, rate: Int): PcmFrames
}

/** [CastAudio] through the player's [TrackOpener] (Prism's stream resolver and the desktop's decoders). */
class TrackCastAudio(private val opener: TrackOpener) : CastAudio {
    private val keys = AtomicLong(-1_000_000)

    override fun probe(song: Song): CastAudio.Probe {
        val t = opener.open(song, 0, keys.decrementAndGet())
        try {
            val rate = t.decoder.sampleRate
            val frames = t.decoder.durationFrames.takeIf { it > 0 } ?: (song.durationSec.toLong() * rate)
            return CastAudio.Probe(rate, frames)
        } finally {
            t.close()
        }
    }

    override fun from(song: Song, frame: Long, rate: Int): PcmFrames {
        val t = opener.open(song, 0, keys.decrementAndGet())
        try {
            if (frame > 0) t.decoder.seek(frame)
        } catch (e: Exception) {
            t.close()
            throw e
        }
        return TrackFrames(t)
    }

    private class TrackFrames(private val t: Track) : PcmFrames {
        override fun read(): ShortArray? {
            val c = t.decoder.read() ?: return null
            return toPcm16(c.data, c.frames)
        }

        override fun close() = t.close()
    }

    companion object {
        /** Stereo float samples (-1..1, interleaved) as 16-bit ones, clipped. */
        fun toPcm16(data: FloatArray, frames: Int): ShortArray {
            val n = (frames * 2).coerceAtMost(data.size)
            return ShortArray(n) { i -> (data[i].coerceIn(-1f, 1f) * 32767f).toInt().toShort() }
        }
    }
}
