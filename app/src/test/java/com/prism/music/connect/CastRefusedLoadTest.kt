package com.prism.music.connect

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * #641 (1.8.9 review): a speaker that refuses a new song while it is still playing the previous one must not count as
 * having taken the new song. Only the song's own link playing on the speaker does.
 */
class CastRefusedLoadTest {
    private val http = OkHttpClient()
    private val l16 = ProtocolInfo.of("audio/L16;rate=48000;channels=2", true)
    private val wav = ProtocolInfo.of("audio/wav", true)

    @Test fun aRefusalWhileTheLastSongPlaysIsStillARefusal() = runBlocking {
        FakeRenderer(refuse = setOf("audio/wav"), gapless = false).use { fake ->
            val ctl = RendererControl(http, Describe.fetch(http, fake.location)!!)
            val first = "http://127.0.0.1:1/cast/t/a.pcm"
            ctl.setUri(first, Didl.song("a", "A", "", null, null, first, l16, 60_000, 10))
            ctl.play()
            // The skip: the next song is refused, and the speaker plays on with the first one.
            val next = "http://127.0.0.1:1/cast/t/b.wav"
            val refused = runCatching { ctl.setUri(next, Didl.song("b", "B", "", null, null, next, wav, 60_000, 10)) }.exceptionOrNull()
            assertTrue(refused is UpnpException)
            // What 1.8.9's first version asked: "is it playing?" Yes, so the refused song was taken for playing.
            assertTrue(ctl.transport().playing)
            assertFalse(Cast.playsAlready(ctl) { it == next })
            // The song it does play counts.
            assertTrue(Cast.playsAlready(ctl) { it == first })
        }
    }

    @Test fun aSpeakerThatCantBeAskedDoesntCount() = runBlocking {
        assertFalse(Cast.playsAlready(unreachable()) { true })
    }

    private fun unreachable(): RendererLink =
        java.lang.reflect.Proxy.newProxyInstance(RendererLink::class.java.classLoader, arrayOf(RendererLink::class.java)) { _, _, _ ->
            throw java.io.IOException("no route")
        } as RendererLink
}
