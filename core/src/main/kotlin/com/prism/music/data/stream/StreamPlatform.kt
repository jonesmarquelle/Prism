package com.prism.music.data.stream

import com.prism.music.core.KeyValueStore
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException

/**
 * What [StreamResolver] needs from the device it runs on. The phone's (`AndroidStreamPlatform` in :app) asks Android's
 * ConnectivityManager, keeps stores in SharedPreferences and solves the player's JavaScript in WebView's sandbox.
 */
interface StreamPlatform {
    /** The network in use is metered (mobile data, a hotspot): Data saver and the mobile-data quality apply. */
    fun isMetered(): Boolean

    /** Which network this is, as an opaque id, to tell one from another (one Wi-Fi from another too); "" if unknown. */
    fun networkId(): String

    /** The small store called [name], kept between runs ([WayMemory.PREFS], "premium_quality"). */
    fun store(name: String): KeyValueStore

    /** The JavaScript sandbox [PlayerJsSolver] runs YouTube's player code in. */
    val jsEngine: JsEngine
}

/**
 * #408: the error a stream's later chunk fails with when its server turns it away ([YouTubeStreamInterceptor]). It must
 * read as the player's own HTTP error, with its code: as a plain IOException it reads as a dropped connection, so playback
 * asked the same client again rather than another one, and a download kept its refused link through all its retries. On
 * the phone that's Media3's `InvalidResponseCodeException` (`Media3RefusedChunk` in :app).
 */
fun interface RefusedChunk {
    /** The error for [code] / [message] at byte [position] of [url]; [cause] says what was refused, for the logs. */
    fun error(code: Int, message: String, cause: IOException, headers: Map<String, List<String>>, url: String, position: Long): IOException

    companion object {
        /** A plain IOException (the desktop's player reads the code from the diagnostics only). */
        val PLAIN = RefusedChunk { _, _, cause, _, _, _ -> IOException(cause.message) }
    }
}

/** [name]'s value in [url]'s query, decoded; null when [url] isn't a URL or hasn't one. */
internal fun queryParameter(url: String, name: String): String? = url.toHttpUrlOrNull()?.queryParameter(name)
