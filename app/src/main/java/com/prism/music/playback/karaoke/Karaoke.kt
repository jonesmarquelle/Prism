package com.prism.music.playback.karaoke

import android.Manifest
import android.content.pm.PackageManager
import android.os.Process
import android.util.Log
import androidx.core.content.ContextCompat
import com.prism.music.AppContainer
import com.prism.music.playback.sing.Separation
import com.prism.music.playback.sing.Sing
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.Executors

/**
 * 1.9.0 Karaoke (preview, off by default): Sing scores the singer. With Settings → Lyrics & Sing → "Score my singing"
 * on, Sing on and its lead voice at none, while Sing's score is on screen and the song plays, the microphone listens; the
 * pitch heard is compared with the song's own vocal pitch ([KaraokeReference], worked out once per song from Sing's
 * separated vocals and kept, a few KB). Nothing heard is kept or sent anywhere: each 20 ms becomes one pitch, and the
 * microphone is let go the moment the switch is off, Sing stops, the voice comes back in, the song ends or pauses, or the
 * score leaves the screen (Prism in the background included).
 *
 * Does nothing at all until the score is on screen ([attach]); with the switch off it isn't shown.
 */
class Karaoke(private val c: AppContainer) {
    /** What the score shows. */
    sealed interface State {
        /** Not scoring (the switch or Sing off, nothing playing). */
        data object Off : State
        /** Waiting for Sing to finish taking this song's voice out (the reference comes from it). */
        data object Waiting : State
        /** Sing's voice separation doesn't run on this phone (only the quick way): no reference can be made. */
        data object NoSeparation : State
        /** The song's own pitch is being worked out. */
        data object Preparing : State
        /** Mostly spoken (rap): not scored for pitch. */
        data object NotScored : State
        /** Sing's lead voice is in: scored only with it at none. */
        data object VoiceOn : State
        /** The microphone isn't allowed ([permission]) or couldn't be opened. */
        data class NoMic(val permission: Boolean) : State
        /** Scoring: [score] so far (NaN before the first note), [listening] now or paused. */
        data class Scoring(val score: Double, val listening: Boolean, val index: Int, val sung: Float) : State
    }

    /** The score at a song's end. */
    data class Final(val songId: String, val title: String, val score: Double) {
        val grade get() = KaraokeScore.grade(score)
    }

    private val _state = MutableStateFlow<State>(State.Off)
    val state: StateFlow<State> = _state
    private val _final = MutableStateFlow<Final?>(null)
    val final: StateFlow<Final?> = _final
    /** The song being scored (its reference and the singer's frames, for the pitch line). */
    @Volatile var scoring: KaraokeScore? = null
        private set
    private var scoringId: String? = null
    private var scoringTitle = ""

    private val main = CoroutineScope(Dispatchers.Main.immediate)
    private val worker by lazy {
        Executors.newSingleThreadExecutor { r ->
            Thread({ Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND); r.run() }, "PrismKaraokeRef").apply { isDaemon = true }
        }.asCoroutineDispatcher()
    }
    private val dir by lazy { File(c.app.filesDir, "karaoke").apply { mkdirs() } }
    private var loop: Job? = null
    private var attached = 0
    private var session: KaraokeSession? = null
    /** References in hand (song id → reference, or null: being made / none to be had). */
    private val refs = HashMap<String, FloatArray>()
    private val making = HashSet<String>()
    private val notScored = HashSet<String>()
    /** The song whose reference is being worked out now. */
    @Volatile private var building: String? = null
    private var lookedFor: String? = null
    private var lookedAt = 0L

    /** The inputs as last read on the main thread, for the microphone's thread ([KaraokeGate]). */
    @Volatile private var inputs = KaraokeGate.Inputs(false, false, 1f, false, null, false, false, false)
    @Volatile private var clock = PlayClock(null, 0, 0, false)
    @Volatile private var micFailed = false

    /** Sing's score came on screen with Prism in the foreground. */
    fun attach() {
        attached++
        micFailed = false
        if (loop?.isActive == true) return
        loop = main.launch {
            while (isActive) {
                tick()
                delay(TICK_MS)
            }
        }
    }

    /** Sing's score left the screen, or Prism went to the background: the microphone stops at once (the score's kept). */
    fun detach() {
        attached = (attached - 1).coerceAtLeast(0)
        if (attached > 0) return
        loop?.cancel(); loop = null
        inputs = inputs.copy(visible = false)
        stopMic()
        if (_state.value is State.Scoring) _state.value = (_state.value as State.Scoring).copy(listening = false)
    }

    /** The switch was turned off: the microphone stops and this song's score is dropped. */
    fun off() {
        inputs = inputs.copy(scoreOn = false)
        stopMic()
        drop()
        _final.value = null
        _state.value = State.Off
    }

    fun dismissFinal() { _final.value = null }

    private fun granted() = ContextCompat.checkSelfPermission(c.app, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    /** On the main thread, ten times a second while attached. */
    private fun tick() {
        val sing = c.sing
        val song = c.player.currentSong.value
        val p = c.player.player
        val playing = c.player.isPlaying.value
        val ended = p?.playbackState == androidx.media3.common.Player.STATE_ENDED
        val scoreOn = c.settings.current.lyrics.singScore
        // A song over (another one on, or the queue's end): its final score.
        if (scoringId != null && (song?.id != scoringId || ended)) finish()
        if (!scoreOn || !sing.onNow || song == null || !sing.canSing(song)) {
            inputs = inputs.copy(scoreOn = scoreOn, singOn = sing.onNow, songId = song?.id, playing = playing)
            stopMic()
            // Sing (or the switch) off: what was sung isn't scored.
            if (!scoreOn || !sing.onNow) drop()
            _state.value = State.Off
            return
        }
        if (ended) { stopMic(); _state.value = State.Off; return }
        val ref = reference(song.id, sing)
        val scored = ref != null && song.id !in notScored
        val granted = granted()
        inputs = KaraokeGate.Inputs(scoreOn, sing.onNow, sing.levelNow, playing, song.id, attached > 0, granted, scored)
        clock = PlayClock(song.id, c.player.position, System.nanoTime(), playing)
        if (!scored) {
            stopMic()
            _state.value = when {
                song.id in notScored -> State.NotScored
                building == song.id -> State.Preparing
                sing.method.value == Separation.QUICK -> State.NoSeparation
                else -> State.Waiting
            }
            return
        }
        if (scoringId != song.id) {
            scoring = KaraokeScore(ref)
            scoringId = song.id
            scoringTitle = song.title
            micFailed = false
        }
        val score = scoring!!
        score.key = sing.semitones.value.toFloat()
        when {
            inputs.voice > KaraokeGate.VOICE_OFF -> { stopMic(); _state.value = State.VoiceOn }
            !granted -> { stopMic(); _state.value = State.NoMic(permission = true) }
            micFailed -> { stopMic(); _state.value = State.NoMic(permission = false) }
            KaraokeGate.listens(inputs) -> {
                startMic(song.id, score)
                if (_state.value !is State.Scoring) _state.value = State.Scoring(score.score(), true, score.lastIndex, Float.NaN)
            }
            else -> {
                stopMic()
                _state.value = State.Scoring(score.score(), false, score.lastIndex, Float.NaN)
            }
        }
    }

    private fun startMic(songId: String, score: KaraokeScore) {
        if (session?.running == true && session?.songId == songId) return
        stopMic()
        session = KaraokeSession(
            songId, score,
            openMic = { AndroidKaraokeMic.open() },
            clock = { clock },
            wanted = { KaraokeGate.listens(inputs) && inputs.songId == songId && c.settings.current.lyrics.singScore && c.sing.onNow && c.sing.levelNow <= KaraokeGate.VOICE_OFF },
            onUpdate = { s, i, sung -> _state.value = State.Scoring(s, true, i, sung) },
            onMicFailed = { micFailed = true },
            priority = { Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO) },
        ).also { it.start() }
    }

    private fun stopMic() {
        val s = session ?: return
        session = null
        s.stop()
    }

    private fun drop() {
        scoring = null
        scoringId = null
    }

    /** The song's over: its final score, when enough of it was sung along to (5 s of its voice heard). */
    private fun finish() {
        stopMic()
        val s = scoring
        val id = scoringId
        drop()
        if (s == null || id == null) return
        val total = s.finish()
        if (s.countedFrames >= FINAL_MIN_FRAMES && !total.isNaN()) _final.value = Final(id, scoringTitle, total)
    }

    /** The reference for [id], loading or making it in the background if need be; null till it's there. */
    private fun reference(id: String, sing: Sing): FloatArray? {
        refs[id]?.let { return it }
        if (id in making || id in notScored) return null
        // Looked for at most once a second (Sing's state is read from its files).
        val now = System.nanoTime()
        if (lookedFor == id && now - lookedAt < 1_000_000_000L) return null
        lookedFor = id; lookedAt = now
        making += id
        main.launch {
            val ref = withContext(worker) {
                runCatching {
                    val file = File(dir, safe(id) + ".kref")
                    file.takeIf { it.isFile }?.readBytes()?.let(KaraokeReference::decode)
                        ?: run {
                            file.delete()
                            // Only from the song's own separation, never the quick way's stand-in.
                            if (sing.status(id) == Sing.Status.Out) make(id, sing)?.also { file.writeBytes(KaraokeReference.encode(it)); trim() } else null
                        }
                }.onFailure { Log.w("PrismKaraoke", "no reference for $id: $it") }.getOrNull()
            }
            making -= id
            if (ref != null) {
                if (KaraokeReference.stepsPerMinute(ref) < KaraokeReference.MIN_STEPS_PER_MINUTE) notScored += id
                if (refs.size > 4) refs.clear()
                refs[id] = ref
            }
        }
        return null
    }

    /** The reference from Sing's separated vocals (about 2 s a song on the A16). */
    private fun make(id: String, sing: Sing): FloatArray? {
        val reader = sing.store.reader(id) ?: return null
        building = id
        try {
            return makeFrom(id, reader)
        } finally {
            building = null
        }
    }

    private fun makeFrom(id: String, reader: com.prism.music.playback.sing.StemStore.Reader): FloatArray? {
        reader.use { r ->
            var at = 0L
            val total = r.meta.totalFrames
            val t0 = System.nanoTime()
            val ref = KaraokeReference.fromVocals(r.meta.rate, read = { out ->
                val n = minOf((out.size / 2).toLong(), total - at).toInt()
                if (n <= 0) 0 else { r.read(at, n, out); at += n; n }
            }, stop = { !c.settings.current.lyrics.singScore })
            Log.i("PrismKaraoke", "reference for $id in ${(System.nanoTime() - t0) / 1_000_000} ms")
            return ref
        }
    }

    /** Keeps the newest [KEEP] references. */
    private fun trim() {
        val files = dir.listFiles { f -> f.name.endsWith(".kref") }?.sortedByDescending { it.lastModified() } ?: return
        files.drop(KEEP).forEach { it.delete() }
    }

    /** Settings → "Clear sung songs": the references go with the vocals they came from. */
    fun clearCache() {
        dir.listFiles()?.forEach { it.delete() }
        refs.clear(); notScored.clear()
    }

    private fun safe(id: String) = id.replace(Regex("[^A-Za-z0-9_-]"), "_")

    companion object {
        const val TICK_MS = 100L
        /** Under this many of the song's voiced frames heard (5 s), no final score. */
        const val FINAL_MIN_FRAMES = 250
        const val KEEP = 500
    }
}
