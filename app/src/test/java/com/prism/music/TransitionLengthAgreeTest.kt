package com.prism.music

import com.prism.music.playback.Transition
import com.prism.music.playback.Transitions
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * C3 (1.8.8.5, from the 1.8.8 check): the transition editor said "Plays 8.8 s long" for a 13 s overlap the engine
 * played for 8,163 ms. The editor fitted it to the songs' listed lengths, the engine to the first song as the player has
 * it (its file, without the silence at its ends), and the engine never capped by the second song (its item has no
 * length). Both now fit through [Transitions.playing], with the same lengths.
 */
class TransitionLengthAgreeTest {
    private val listedFrom = 26_400L
    private val playedFrom = 24_490L
    private val t = Transition(outMs = 4_000, inMs = 0, lengthMs = 13_000)

    @Test fun theEditorShowsWhatTheEnginePlays() {
        val editor = Transitions.playing(t, listedFrom, playedFrom, toListedMs = 200_000)
        val engine = Transitions.playing(t, 0L, playedFrom, toListedMs = 200_000)
        assertEquals(8_163L, engine.lengthMs)
        assertEquals(engine, editor)
    }

    @Test fun theSecondSongsLengthCapsTheEngineAsItDoesTheEditor() {
        val editor = Transitions.playing(t, 200_000, null, toListedMs = 24_000)
        val engine = Transitions.playing(t, 0L, 200_000, toListedMs = 24_000)
        assertEquals(8_000L, engine.lengthMs)
        assertEquals(editor.lengthMs, engine.lengthMs)
    }

    @Test fun beforeThePlayerHasItTheListedLengthIsUsed() {
        assertEquals(8_800L, Transitions.playing(t, listedFrom, null, 200_000).lengthMs)
    }
}
