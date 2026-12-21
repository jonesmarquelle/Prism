package com.prism.music.data.stream

import com.prism.music.data.innertube.InnerTube
import com.prism.music.data.prefs.CurrentSettings
import desktop.core.DesktopCore
import desktop.core.DesktopStreamPlatform
import desktop.core.V8JsEngine
import okhttp3.OkHttpClient

/*
 * The desktop's way to make :core's stream parts, as they were made before the :core move (same arguments), so no
 * caller changed: the computer's side is desktop.core's ([DesktopStreamPlatform], [V8JsEngine]).
 */

/** Prism's [StreamResolver] on this computer: its small stores are [context]'s prefs files, the player's JavaScript runs on V8. */
fun StreamResolver(context: android.content.Context, http: OkHttpClient, settings: CurrentSettings, innerTube: InnerTube): StreamResolver {
    DesktopCore.install()
    return StreamResolver(DesktopStreamPlatform(context), http, settings, innerTube)
}

/** The player-JS solver on V8 ([context] is the caller's, kept for the calls made before the move). */
@Suppress("UNUSED_PARAMETER")
fun PlayerJsSolver(context: android.content.Context, http: OkHttpClient): PlayerJsSolver {
    DesktopCore.install()
    return PlayerJsSolver(http, V8JsEngine())
}
