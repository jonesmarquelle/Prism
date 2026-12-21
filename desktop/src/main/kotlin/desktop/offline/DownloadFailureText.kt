package desktop.offline

import com.prism.music.R
import com.prism.music.tr
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/**
 * Why a download failed, in one short line for Failed downloads: the phone's DownloadFailures (#98), with the phone's
 * words, read from what the desktop's fetch ends on instead of Media3's exceptions. "The phone" lines have the
 * computer's own words.
 */
object DownloadFailureText {
    fun describe(e: Throwable?): String {
        if (e == null) return tr(R.string.it_stopped_without_saying_why)
        val chain = generateSequence(e) { it.cause }.take(10).toList()
        val http = chain.firstNotNullOfOrNull { it as? FetchRefusedException }
        val messages = chain.mapNotNull { it.message?.lowercase() }
        return when {
            http != null -> when (http.code) {
                403 -> tr(R.string.youtube_refused_the_download_link_403)
                404, 410 -> tr(R.string.youtube_no_longer_has_this_song, http.code)
                416 -> tr(R.string.the_saved_part_didn_t_match)
                429 -> tr(R.string.youtube_asked_prism_to_slow_down)
                in 500..599 -> tr(R.string.youtube_had_trouble_answering_try_again, http.code)
                else -> tr(R.string.youtube_answered_with_an_error, http.code)
            }
            FileFetcher.isOutOfSpace(e) -> tr(R.string.d_offline_out_of_space)
            chain.any { it is UnknownHostException || it is ConnectException || it is NoRouteToHostException } -> tr(R.string.d_offline_was_offline)
            chain.any { it is SocketTimeoutException } -> tr(R.string.the_connection_timed_out)
            chain.any { it is SSLException } -> tr(R.string.couldn_t_connect_securely_public_wi)
            messages.any { "sign in" in it || "login_required" in it || "age" in it && "restrict" in it } ->
                tr(R.string.needs_a_signed_in_account_age)
            messages.any { "unavailable" in it || "not available" in it } -> tr(R.string.this_song_isn_t_available_to)
            chain.any { it is IOException } -> tr(R.string.the_connection_dropped_part_way)
            else -> tr(R.string.something_went_wrong)
        }
    }

    /** Failed because the network was gone: tried again by itself when it's back. */
    fun wasOffline(e: Throwable?): Boolean =
        e != null && generateSequence(e) { it.cause }.take(10).any { it is UnknownHostException || it is ConnectException || it is NoRouteToHostException }
}
