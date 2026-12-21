package com.prism.music.core

/**
 * Where :core's log lines go. Two kinds: [i] / [w] are the developer log (Android's Logcat on the phone), [diag] is
 * Prism's own diagnostics log, the one the listener can share from Settings (the phone's `AudioDiagnostics`). Each app
 * sets [sink] once at start; unset (plain JVM tests), [w] prints to the console and the rest is dropped. Never pass a cookie, token or
 * anything personal to either.
 */
object CoreLog {
    interface Sink {
        fun info(tag: String, message: String)
        fun warn(tag: String, message: String, error: Throwable?)
        /** One line in Prism's diagnostics log, under [area] ("stream", "lyrics", "history" and so on). */
        fun diag(area: String, line: String)
    }

    @Volatile var sink: Sink? = null

    fun i(tag: String, message: String) {
        val s = sink ?: return
        runCatching { s.info(tag, message) }
    }

    fun w(tag: String, message: String, error: Throwable? = null) {
        val s = sink ?: return System.err.println("W/$tag: $message${error?.let { "\n$it" }.orEmpty()}")
        runCatching { s.warn(tag, message, error) }
    }

    /** A line for the diagnostics log; never throws (it was always called inside runCatching). */
    fun diag(area: String, line: String) {
        runCatching { sink?.diag(area, line) }
    }
}
