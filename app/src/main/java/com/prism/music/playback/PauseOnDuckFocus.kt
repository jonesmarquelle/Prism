package com.prism.music.playback

import android.content.Context
import android.media.AudioAttributes as PlatformAudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import androidx.media3.common.Player

/**
 * Settings → Playback → "Pause for navigation voice" (1.8.9.5, I41 #627, off by default):
 * when another app (Google Maps, Waze, Android Auto navigation, voice assistant) requests
 * transient duckable audio focus (`AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK`), Prism pauses the
 * music and resumes once focus returns instead of lowering the volume.
 *
 * Media3's built-in `AudioFocusManager` only pauses on duck when `contentType == SPEECH`,
 * which would mislabel music to the platform (spatialization, Dolby, EQ, Android Auto).
 * So while this setting is on (and the phone plays its own sound), ExoPlayer's focus handling
 * is off (keeping `USAGE_MEDIA` + `CONTENT_TYPE_MUSIC`) and this class holds audio focus,
 * requested with `setWillPauseWhenDucked(true)` and `setAcceptsDelayedFocusGain(true)`.
 * Which of the two holds focus, if either, is decided in one place: [FocusRoute].
 *
 * An instance only exists while the setting is on, so a may-duck loss always pauses here
 * (there is no ducking path: with the setting off ExoPlayer handles focus and ducks itself).
 */
class PauseOnDuckFocus(
    private val focus: FocusPort,
    private val controls: Controls,
) : Player.Listener {

    /** What [PauseOnDuckFocus] needs from the player. */
    interface Controls {
        val playWhenReady: Boolean
        val playbackState: Int
        fun pause()
        fun play()
    }

    /**
     * Thin seam over Android's [AudioManager] focus API (swapped out in unit tests). Every request is made with
     * `willPauseWhenDucked = true`. [onChange] gets the focus changes for this request; a port may hand changes of an
     * earlier request to an earlier [onChange], which [PauseOnDuckFocus] then ignores.
     */
    interface FocusPort {
        fun request(onChange: (Int) -> Unit): Int
        fun abandon()
    }

    private var hasFocus = false
    private var resumeOnGain = false
    /** The `playWhenReady` our own [Controls.pause] / [Controls.play] is about to report. */
    private var expectPlayWhenReady: Boolean? = null
    private var released = false
    /** Counts requests (and abandons): a focus change for an older one is stale and ignored. */
    private var requestGen = 0

    /** The music is paused for a voice (or a delayed focus) and plays on when focus returns. */
    val waitingToResume: Boolean get() = resumeOnGain

    /** Synchronizes focus with the player's current state (call right after attaching). */
    fun sync() {
        if (released) return
        if (controls.playWhenReady && activeState(controls.playbackState)) {
            requestFocus()
        }
    }

    /**
     * The listener asked for a pause (the app, the notification, a headset, Android Auto: everything through the media
     * session). While we hold the music paused for a navigation voice `playWhenReady` is already false, so that pause
     * fires no [onPlayWhenReadyChanged]; this is where it cancels the resume.
     */
    fun listenerPaused() {
        if (released) return
        expectPlayWhenReady = null
        if (resumeOnGain) {
            resumeOnGain = false
            abandonFocus()
            AudioDiagnostics.log("state", "stays paused: paused by the listener while the navigation voice spoke")
        }
    }

    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
        if (released) return
        if (expectPlayWhenReady == playWhenReady) {
            expectPlayWhenReady = null
            return
        }
        expectPlayWhenReady = null
        if (playWhenReady) {
            resumeOnGain = false
            if (activeState(controls.playbackState)) requestFocus()
        } else {
            // The listener paused manually (or playback was stopped): do not auto-resume on next gain.
            resumeOnGain = false
            abandonFocus()
        }
    }

    override fun onPlaybackStateChanged(playbackState: Int) {
        if (released) return
        if (playbackState == Player.STATE_IDLE || playbackState == Player.STATE_ENDED) {
            resumeOnGain = false
            abandonFocus()
        } else if (controls.playWhenReady && !hasFocus && !resumeOnGain) {
            requestFocus()
        }
    }

    /** Handles an [AudioManager.OnAudioFocusChangeListener] callback. */
    fun onFocusChange(focusChange: Int) {
        if (released) return
        when (focusChange) {
            AudioManager.AUDIOFOCUS_GAIN -> {
                hasFocus = true
                if (resumeOnGain) {
                    resumeOnGain = false
                    if (!controls.playWhenReady && activeState(controls.playbackState)) {
                        expectPlayWhenReady = true
                        controls.play()
                        AudioDiagnostics.log("state", "playing on: audio focus returned")
                    }
                }
            }
            AudioManager.AUDIOFOCUS_LOSS -> {
                hasFocus = false
                resumeOnGain = false
                abandonFocus()
                if (controls.playWhenReady) {
                    expectPlayWhenReady = false
                    controls.pause()
                    AudioDiagnostics.log("state", "paused: audio focus lost")
                }
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                hasFocus = false
                if (controls.playWhenReady) {
                    resumeOnGain = true
                    expectPlayWhenReady = false
                    controls.pause()
                    AudioDiagnostics.log(
                        "state",
                        if (focusChange == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) "paused: transient audio focus loss"
                        else "paused: navigation voice (may-duck focus loss)",
                    )
                }
            }
        }
    }

    fun release() {
        if (released) return
        released = true
        resumeOnGain = false
        abandonFocus()
    }

    private fun requestFocus() {
        if (hasFocus) return
        val gen = ++requestGen
        val result = focus.request { change -> if (gen == requestGen) onFocusChange(change) }
        when (result) {
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED -> {
                hasFocus = true
                resumeOnGain = false
            }
            AudioManager.AUDIOFOCUS_REQUEST_DELAYED -> {
                hasFocus = false
                resumeOnGain = true
                if (controls.playWhenReady) {
                    expectPlayWhenReady = false
                    controls.pause()
                }
            }
            else -> {
                hasFocus = false
                resumeOnGain = false
                if (controls.playWhenReady) {
                    expectPlayWhenReady = false
                    controls.pause()
                }
            }
        }
    }

    private fun abandonFocus() {
        hasFocus = false
        requestGen++
        focus.abandon()
    }

    private fun activeState(state: Int): Boolean =
        state != Player.STATE_IDLE && state != Player.STATE_ENDED

    /**
     * Real Android [AudioManager] implementation (API 26+, matches Prism's `minSdk = 26`). One [AudioFocusRequest]
     * (one listener, so one focus client) is built once and reused for every request: Android then treats a new request
     * as the same client moving to the top of its focus stack, and never sends the "old" request a loss for it.
     */
    class PlatformFocus(context: Context, handler: Handler = Handler(Looper.getMainLooper())) : FocusPort {
        private val audioManager = context.getSystemService(AudioManager::class.java)
        /** Where focus changes go now; null after [abandon] (so a change already queued is dropped). */
        private var listener: ((Int) -> Unit)? = null
        private val req: AudioFocusRequest = buildRequest(handler) { change -> listener?.invoke(change) }
        private var held = false

        override fun request(onChange: (Int) -> Unit): Int {
            val am = audioManager ?: return AudioManager.AUDIOFOCUS_REQUEST_FAILED
            listener = onChange
            held = true
            return runCatching { am.requestAudioFocus(req) }.getOrDefault(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
        }

        override fun abandon() {
            listener = null
            if (!held) return
            held = false
            runCatching { audioManager?.abandonAudioFocusRequest(req) }
        }

        companion object {
            internal fun buildRequest(handler: Handler, onChange: (Int) -> Unit): AudioFocusRequest =
                AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                    .setAudioAttributes(
                        PlatformAudioAttributes.Builder()
                            .setUsage(PlatformAudioAttributes.USAGE_MEDIA)
                            .setContentType(PlatformAudioAttributes.CONTENT_TYPE_MUSIC)
                            .build(),
                    )
                    .setWillPauseWhenDucked(true)
                    .setAcceptsDelayedFocusGain(true)
                    .setOnAudioFocusChangeListener({ change -> onChange(change) }, handler)
                    .build()
        }
    }
}

/** Who holds the phone's audio focus for the main player. */
enum class FocusHolder {
    /** ExoPlayer's own focus handling (the setting off, the phone playing its own sound). */
    PLAYER,
    /** [PauseOnDuckFocus] ("Pause for navigation voice" on, the phone playing its own sound). */
    PAUSE_ON_DUCK,
    /** Nobody: casting, the phone's own player muted, so it mustn't pause other apps or be paused by a notification. */
    NONE,
}

/** The one decision, for casting and the setting alike. */
fun focusHolder(local: Boolean, pauseOnDuck: Boolean): FocusHolder = when {
    !local -> FocusHolder.NONE
    pauseOnDuck -> FocusHolder.PAUSE_ON_DUCK
    else -> FocusHolder.PLAYER
}

/**
 * Applies [focusHolder] as casting starts and stops ([update] `local`) and as the setting changes ([update]
 * `pauseOnDuck`). Main thread only.
 *
 * The handover can't pause the music: ExoPlayer applies `handleAudioFocus` on its playback thread, later than it's
 * asked. So [PauseOnDuckFocus] lets go first, synchronously, before ExoPlayer is asked to take focus; and the other way,
 * ExoPlayer is asked to let go and [PauseOnDuckFocus] only starts (and requests focus, when playing) once the player
 * has worked through that request ([Port.afterPlayer]). Were both to hold focus at once, Android would give one of them
 * a permanent loss, and it would pause.
 */
class FocusRoute(private val port: Port, pauseOnDuck: Boolean, local: Boolean = true) {
    interface Port {
        /** `player.setAudioAttributes(…, on)`. */
        fun setPlayerHandlesFocus(on: Boolean)
        /** Runs [block] on the main thread once the player has applied what it was asked before (a player message). */
        fun afterPlayer(block: () -> Unit)
        /** Makes and attaches a [PauseOnDuckFocus], synced with the player (it requests focus when playing). */
        fun startOurs()
        /**
         * Releases and detaches it (abandoning focus); a no-op when there is none. True when it was holding the music
         * paused for a voice (it would have played on when the voice ended).
         */
        fun stopOurs(): Boolean
        /** `player.play()`. */
        fun resume()
    }

    private var local = local
    private var pauseOnDuck = pauseOnDuck
    /** What's applied (or on its way: a [Port.afterPlayer] still to run for [FocusHolder.PAUSE_ON_DUCK]). */
    var holder: FocusHolder = focusHolder(local, pauseOnDuck)
        private set
    private var gen = 0
    private var released = false

    init {
        // At start the player was built with this same decision (`handleAudioFocus` = holder == PLAYER), so ours
        // takes focus straight away: no gap with nobody holding it.
        if (holder == FocusHolder.PAUSE_ON_DUCK) port.startOurs()
    }

    fun update(local: Boolean = this.local, pauseOnDuck: Boolean = this.pauseOnDuck) {
        if (released) return
        this.local = local
        this.pauseOnDuck = pauseOnDuck
        val want = focusHolder(local, pauseOnDuck)
        if (want == holder) return
        val from = holder
        holder = want
        val g = ++gen
        // Let go first.
        // Switched off while a navigation voice has the music paused: ours takes the pending resume with it, so the music
        // plays on once the player has focus again (it would otherwise stay paused for good).
        val resume = from == FocusHolder.PAUSE_ON_DUCK && port.stopOurs()
        if (from == FocusHolder.PLAYER) port.setPlayerHandlesFocus(false)
        when (want) {
            FocusHolder.PLAYER -> { port.setPlayerHandlesFocus(true); if (resume) port.resume() }
            // Even from NONE: an earlier "let go" may still be on its way to the player.
            FocusHolder.PAUSE_ON_DUCK -> port.afterPlayer { if (g == gen && !released) port.startOurs() }
            FocusHolder.NONE -> Unit
        }
    }

    fun release() {
        if (released) return
        released = true
        gen++
        port.stopOurs()
    }
}
