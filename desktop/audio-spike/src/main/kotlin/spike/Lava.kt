package spike

import com.sedmelluq.discord.lavaplayer.format.StandardAudioDataFormats
import com.sedmelluq.discord.lavaplayer.player.AudioLoadResultHandler
import com.sedmelluq.discord.lavaplayer.player.DefaultAudioPlayerManager
import com.sedmelluq.discord.lavaplayer.source.http.HttpAudioSourceManager
import com.sedmelluq.discord.lavaplayer.tools.FriendlyException
import com.sedmelluq.discord.lavaplayer.track.AudioPlaylist
import com.sedmelluq.discord.lavaplayer.track.AudioTrack
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/** Candidate C (comparison only): lavaplayer's HTTP source, container probes and native decoders; 48 kHz PCM out. */
class LavaEngine(url: String) : Engine {
    override val name = "lavaplayer 2.2.7"
    private val manager = DefaultAudioPlayerManager().apply {
        configuration.outputFormat = StandardAudioDataFormats.COMMON_PCM_S16_LE
        registerSourceManager(HttpAudioSourceManager())
    }
    private val track: AudioTrack
    private val player = manager.createPlayer()
    override val sampleRate = 48000
    override val channels = 2
    override val durationSec: Double

    init {
        val f = CompletableFuture<AudioTrack>()
        manager.loadItem(url, object : AudioLoadResultHandler {
            override fun trackLoaded(t: AudioTrack) { f.complete(t) }
            override fun playlistLoaded(p: AudioPlaylist) { f.complete(p.tracks.first()) }
            override fun noMatches() { f.completeExceptionally(IllegalStateException("no match")) }
            override fun loadFailed(e: FriendlyException) { f.completeExceptionally(e) }
        })
        track = f.get(20, TimeUnit.SECONDS)
        durationSec = track.duration / 1000.0
        player.playTrack(track)
    }

    override fun seek(sec: Double) { val t = player.playingTrack ?: return; t.position = (sec * 1000).toLong(); skipOld = true; target = sec }
    private var skipOld = false
    private var target = 0.0

    override fun next(): Pcm? {
        while (true) {
            val fr = player.provide(200, TimeUnit.MILLISECONDS)
            if (fr == null) { if (player.playingTrack == null) return null else continue }
            val t = fr.timecode / 1000.0
            if (skipOld && t < target - 0.5) continue // frames buffered before the seek
            skipOld = false
            val bb = ByteBuffer.wrap(fr.data).order(ByteOrder.LITTLE_ENDIAN)
            val n = fr.data.size / 2
            val out = FloatArray(n) { bb.getShort(it * 2) / 32768f }
            return Pcm(out, n / 2, t)
        }
    }

    override fun close() { player.destroy(); manager.shutdown() }
}
