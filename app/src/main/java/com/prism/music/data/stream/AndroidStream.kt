package com.prism.music.data.stream

import android.content.Context
import android.net.ConnectivityManager
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import com.prism.music.CoreWiring
import com.prism.music.asStore
import com.prism.music.core.KeyValueStore
import com.prism.music.data.innertube.InnerTube
import com.prism.music.data.prefs.SettingsRepository
import okhttp3.OkHttpClient
import java.io.IOException

/** The phone's [StreamPlatform]: Android's network state, SharedPreferences, and WebView's JavaScript sandbox. */
class AndroidStreamPlatform(private val context: Context) : StreamPlatform {
    override fun isMetered(): Boolean {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
        return cm.isActiveNetworkMetered
    }

    override fun networkId(): String =
        context.getSystemService(ConnectivityManager::class.java)?.activeNetwork?.toString().orEmpty()

    override fun store(name: String): KeyValueStore = context.getSharedPreferences(name, Context.MODE_PRIVATE).asStore()

    override val jsEngine: JsEngine by lazy { AndroidJsEngine(context) }
}

/** The phone's [StreamResolver], as it was always made: from the app's context and its settings. */
fun StreamResolver(
    context: Context,
    http: OkHttpClient,
    settings: SettingsRepository,
    innerTube: InnerTube,
    /** The IPv4-only step's address lookup (#408). */
    ipv4Dns: okhttp3.Dns = Ipv4OnlyDns(),
): StreamResolver {
    CoreWiring.install()
    return StreamResolver(AndroidStreamPlatform(context), http, settings, innerTube, ipv4Dns)
}

/**
 * #408: a later chunk turned away fails as a turned-away first one does: as Media3's own HTTP error, with its code, so
 * playback asks another client and a download drops the refused link ([YouTubeStreamInterceptor]'s `refusedChunk`).
 */
@OptIn(UnstableApi::class)
object Media3RefusedChunk : RefusedChunk {
    override fun error(code: Int, message: String, cause: IOException, headers: Map<String, List<String>>, url: String, position: Long): IOException =
        HttpDataSource.InvalidResponseCodeException(
            code, message, cause, headers, DataSpec.Builder().setUri(url).setPosition(position).build(), ByteArray(0),
        )
}
