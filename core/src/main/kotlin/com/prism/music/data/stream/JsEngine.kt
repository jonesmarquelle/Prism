package com.prism.music.data.stream

import java.io.IOException

/**
 * A JavaScript engine [PlayerJsSolver] runs yt-dlp's EJS solver in: WebView's V8 sandbox on the phone
 * (`AndroidJsEngine` in :app), V8 on the desktop. The solver opens one [JsContext] at a time and calls it from one
 * thread at a time.
 */
interface JsEngine {
    /**
     * A fresh context with nothing loaded. Throws [StreamException] when this device can't run one at all (said to the
     * listener as it is), an [IOException] when it couldn't start this time.
     */
    fun open(): JsContext

    /** yt-dlp's EJS script [name] ("yt.solver.lib.min.js", "yt.solver.core.min.js"): the app's assets/ejs/ copy. */
    fun ejs(name: String): String

    /** Throws when the solver is called on a thread it mustn't block (the phone's main thread). */
    fun checkThread() {}
}

/** One JavaScript context: what's evaluated in it stays loaded for the next evaluation. */
interface JsContext {
    /**
     * Evaluates [script] and returns its result as a string, waiting up to [timeoutS] seconds. [large]: the script is
     * YouTube's whole player (~2.5 MB), which some engines take another way. Throws [JsScriptException] when the script
     * itself threw (the context is still good), any other [IOException] when the context failed (it's then dropped).
     */
    fun evaluate(script: String, timeoutS: Long, large: Boolean = false): String

    fun close()
}

/** The script threw: the context is still good to use. */
class JsScriptException(message: String, cause: Throwable? = null) : IOException(message, cause)
