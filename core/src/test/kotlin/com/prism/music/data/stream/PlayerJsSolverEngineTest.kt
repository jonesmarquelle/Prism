package com.prism.music.data.stream

import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

/**
 * The player solver moved to :core (1.9.0 desktop plan, D1) with the JavaScript engine behind [JsEngine]: the phone's
 * WebView sandbox and the desktop's V8 each fill it in. What the solver does around the engine stays as it was on the
 * phone: EJS is loaded once per context, a script that throws keeps the context, a context that fails is dropped and a
 * fresh one opened, and a player copy EJS can't load falls back to the next one (yt-dlp #18123).
 */
class PlayerJsSolverEngineTest {
    private val playerId = "1a2b3c4d"

    /** YouTube: the iframe API names [playerId]; each copy of the player carries its signature timestamp. */
    private val asked = mutableListOf<String>()
    private val http = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
        val url = chain.request().url.toString()
        asked += url
        val body = when {
            url.endsWith("/iframe_api") -> """var scriptUrl = 'https:\/\/www.youtube.com\/s\/player\/$playerId\/www-widgetapi.vflset\/www-widgetapi.js';"""
            url.contains("/s/player/$playerId/") -> "var x = {signatureTimestamp:20123}; /* ${url.substringAfterLast('/')} */"
            else -> return@Interceptor Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(404).message("Not Found")
                .body(ByteArray(0).toResponseBody(null)).build()
        }
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK").body(body.toResponseBody(null)).build()
    }).build()

    /** An engine that answers as EJS would, and can be told to fail. */
    private class FakeEngine : JsEngine {
        var opened = 0
        var closed = 0
        var threadChecks = 0
        val ejsRead = mutableListOf<String>()
        /** Player copies (by their file name) whose prismLoad answers with an error instead of "ok". */
        var wontLoad = setOf<String>()
        /** The next prismSolve throws this. */
        var nextSolveThrows: IOException? = null
        /** The next EJS load throws this (EJS itself threw, or the engine gave up while loading it). */
        var nextEjsThrows: IOException? = null
        /** The next prismLoad throws this (the device can't take the large player script). */
        var nextLoadThrows: Exception? = null
        val loaded = mutableListOf<String>()

        override fun ejs(name: String): String = name.also { ejsRead += it }
        override fun checkThread() { threadChecks++ }

        override fun open(): JsContext {
            opened++
            return object : JsContext {
                var ejsLoaded = false
                override fun evaluate(script: String, timeoutS: Long, large: Boolean): String = when {
                    script.startsWith("prismLoad(") -> {
                        nextLoadThrows?.let { nextLoadThrows = null; throw it }
                        check(ejsLoaded) { "the player was loaded before EJS" }
                        assertTrue("the player goes the large way", large)
                        val copy = Regex("""/\* (\S+) \*/""").find(script)!!.groupValues[1]
                        loaded += copy
                        if (copy in wontLoad) "TypeError: a.addOnDisposeCallback is not a function" else "ok"
                    }
                    script.startsWith("prismSolve.apply(null, ") -> {
                        nextSolveThrows?.let { nextSolveThrows = null; throw it }
                        val (sig, n) = Regex("""\["(.*?)","(.*?)"]""").find(script)!!.destructured
                        """{"sig":"${sig.reversed()}","n":"${n.uppercase()}"}"""
                    }
                    else -> {
                        nextEjsThrows?.let { nextEjsThrows = null; throw it }
                        assertTrue("EJS comes with the locale guard", script.startsWith(PlayerJsSolver.LOCALE_GUARD))
                        assertTrue(script.contains("yt.solver.lib.min.js") && script.contains("yt.solver.core.min.js"))
                        ejsLoaded = true
                        "ready"
                    }
                }

                override fun close() { closed++ }
            }
        }
    }

    @Test fun solvesInTheEnginesContextLoadingEjsOnce() {
        val engine = FakeEngine()
        val solver = PlayerJsSolver(http, engine)
        assertEquals(playerId to 20123, solver.currentPlayer())
        assertEquals("cba" to "XYZ", solver.solve(playerId, "abc", "xyz"))
        assertEquals("fed" to "UVW", solver.solve(playerId, "def", "uvw"))
        assertEquals(1, engine.opened)
        assertEquals(listOf("yt.solver.lib.min.js", "yt.solver.core.min.js"), engine.ejsRead)
        assertEquals("the TV copy, loaded once", listOf("tv-player-ias.js"), engine.loaded)
        assertEquals("each solve asks the engine whether this thread may block", 2, engine.threadChecks)
    }

    @Test fun aScriptThatThrowsKeepsTheContext() {
        val engine = FakeEngine()
        val solver = PlayerJsSolver(http, engine)
        solver.solve(playerId, "abc", "xyz")
        engine.nextSolveThrows = JsScriptException("Player JS failed: ReferenceError")
        try {
            solver.solve(playerId, "abc", "xyz")
            fail("the script's error comes through")
        } catch (e: IOException) {
            assertEquals("Player JS failed: ReferenceError", e.message)
        }
        assertEquals("cba" to "XYZ", solver.solve(playerId, "abc", "xyz"))
        assertEquals(1, engine.opened)
        assertEquals(0, engine.closed)
    }

    @Test fun aContextThatFailsIsDroppedAndTheNextSolveOpensAnother() {
        val engine = FakeEngine()
        val solver = PlayerJsSolver(http, engine)
        solver.solve(playerId, "abc", "xyz")
        engine.nextSolveThrows = IOException("Player JS failed: isolate died")
        try {
            solver.solve(playerId, "abc", "xyz")
            fail("the failure comes through")
        } catch (e: IOException) {
            assertEquals("Player JS failed: isolate died", e.message)
        }
        assertEquals(1, engine.closed)
        assertEquals("cba" to "XYZ", solver.solve(playerId, "abc", "xyz"))
        assertEquals(2, engine.opened)
        solver.close()
        assertEquals(2, engine.closed)
    }

    @Test fun aCopyEjsCantLoadFallsBackToTheDesktopCopy() {
        val engine = FakeEngine().apply { wontLoad = setOf("tv-player-ias.js") }
        val solver = PlayerJsSolver(http, engine)
        assertEquals("cba" to "XYZ", solver.solve(playerId, "abc", "xyz"))
        assertEquals(listOf("tv-player-ias.js", "base.js"), engine.loaded)
        assertTrue(asked.any { it.endsWith("/$playerId/player_ias.vflset/en_US/base.js") })
        assertEquals("the same context tries the next copy", 1, engine.opened)
    }

    @Test fun noCopyLoadsSaysWhy() {
        val engine = FakeEngine().apply { wontLoad = setOf("tv-player-ias.js", "base.js") }
        try {
            PlayerJsSolver(http, engine).solve(playerId, "abc", null)
            fail("nothing could be solved")
        } catch (e: IOException) {
            assertEquals("Player JS $playerId: TypeError: a.addOnDisposeCallback is not a function", e.message)
        }
    }

    @Test fun aDeviceThatCantRunJavaScriptSaysSo() {
        val engine = object : JsEngine {
            override fun open(): JsContext = throw StreamException("Update Android System WebView to play this song")
            override fun ejs(name: String) = ""
        }
        try {
            PlayerJsSolver(http, engine).solve(playerId, "abc", null)
            fail("nothing could be solved")
        } catch (e: StreamException) {
            assertEquals("Update Android System WebView to play this song", e.message)
        }
    }

    /**
     * Neon's read of the :core move: a context whose EJS load failed was kept, so every later solve called a context
     * without prismLoad in it ("prismLoad is not defined") until Prism restarted. Now it's closed, and the next solve
     * opens a fresh one, whether EJS itself threw or the engine gave up.
     */
    @Test fun aContextWhoseEjsFailedToLoadIsClosedAndTheNextSolveStartsAfresh() {
        for (failure in listOf(JsScriptException("SyntaxError: Unexpected token"), IOException("Player JS failed: timed out"))) {
            val engine = FakeEngine().apply { nextEjsThrows = failure }
            val solver = PlayerJsSolver(http, engine)
            try {
                solver.solve(playerId, "abc", "xyz")
                fail("EJS didn't load")
            } catch (e: IOException) {
                assertEquals(failure.message, e.message)
            }
            assertEquals("the half-made context is let go ($failure)", 1, engine.closed)
            assertEquals("cba" to "XYZ", solver.solve(playerId, "abc", "xyz"))
            assertEquals(2, engine.opened)
            assertEquals("the player loads in the fresh context only", listOf("tv-player-ias.js"), engine.loaded)
        }
    }

    /** The device can't take the player's large script: said as it is, and the context is let go (Neon's read). */
    @Test fun aDeviceThatCantTakeThePlayerLetsTheContextGo() {
        val engine = FakeEngine().apply { nextLoadThrows = StreamException("Update Android System WebView to play this song") }
        val solver = PlayerJsSolver(http, engine)
        try {
            solver.solve(playerId, "abc", "xyz")
            fail("nothing could be solved")
        } catch (e: StreamException) {
            assertEquals("Update Android System WebView to play this song", e.message)
        }
        assertEquals(1, engine.closed)
        assertEquals("cba" to "XYZ", solver.solve(playerId, "abc", "xyz"))
        assertEquals(2, engine.opened)
    }
}
