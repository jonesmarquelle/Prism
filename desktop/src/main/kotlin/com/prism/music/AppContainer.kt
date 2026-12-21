package com.prism.music

import com.prism.music.data.lyrics.LyricsRepository
import com.prism.music.data.lyrics.LyricsTranslator
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.AppSettings
import com.prism.music.playback.PlayerConnection
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Desktop stand-in for the phone's AppContainer, as far as the shared drawing reaches for it (ui/theme/Theme.kt's
 * LocalContainer, read by the lyrics renderer, the player's and the pages' backgrounds and the ambient frost). The desktop
 * wires its real parts in desktop.app.Main; the full player and the pages provide one through
 * desktop.ui.shared.SharedDrawing. Every part has a quiet default, so tests and previews need nothing.
 */
class AppContainer(
    /** The settings drawn with: the shared code reads only `settings.flow`. */
    val settings: SettingsSource = SettingsSource(),
    /** The playing song, its place and clock, for the lyrics and the backgrounds. */
    val player: PlayerConnection = PlayerConnection(),
    /** The lyric services (the phone's own repository); the desktop's lyrics come through desktop.ui.lyrics.LyricsLoader. */
    lyrics: (() -> LyricsRepository)? = null,
    /** The lyrics' translation (the phone's own LyricsTranslator, on the computer's connection). */
    translator: (() -> LyricsTranslator)? = null,
    val network: NetworkState = NetworkState(),
    val romanizer: Romanizing = Romanizing(),
    val models: com.prism.music.data.ModelStore = com.prism.music.data.ModelStore(),
    val library: RecentSongs = RecentSongs(),
    /** What Replay counts (the phone's ImportsRepository.replay()): this computer's plays (desktop.replay.DesktopReplay). */
    val imports: Imports = Imports(),
    /** The data folder, for the shared code that keeps small files (MilestoneWatch's prefs on the phone). */
    val app: android.content.Context = android.content.Context(),
    val scope: kotlinx.coroutines.CoroutineScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob()),
) {
    val lyrics: LyricsRepository by lazy { lyrics?.invoke() ?: OfflineParts.lyrics() }
    val translator: LyricsTranslator by lazy { translator?.invoke() ?: OfflineParts.translator() }

    /** The settings as a flow (the phone's SettingsRepository.flow), set by whoever draws with them. */
    class SettingsSource(initial: AppSettings = AppSettings()) {
        private val state = MutableStateFlow(initial)
        val flow: StateFlow<AppSettings> = state
        fun set(s: AppSettings) { if (state.value !== s) state.value = s }
        /** The settings now (the phone's SettingsRepository.current). */
        val current: AppSettings get() = state.value
    }

    /** The phone's ImportsRepository as far as Replay reads it: what it counts. No plays unless given some. */
    class Imports(private val stats: () -> com.prism.music.data.imports.PlayStats = { desktop.replay.NoPlays }) {
        fun replay(): com.prism.music.data.imports.PlayStats = stats()
    }

    /** The monthly recap (the shared Recap.kt), on [imports]. */
    val recaps: com.prism.music.data.Recaps by lazy { com.prism.music.data.Recaps(this) }

    /** The phone's NetworkState: a computer is never on metered mobile data, and is taken as online. */
    class NetworkState {
        val metered: StateFlow<Boolean> = MutableStateFlow(false)
        val online: StateFlow<Boolean> = MutableStateFlow(true)
    }

    /**
     * The phone's Romanizer as far as the lyrics page reads it: the listener's per-song pick (true: romanize this song,
     * false: don't) and whether Japanese still waits for its reading data (never on the desktop: it romanizes with its
     * own dictionary, desktop.ui.lyrics.DesktopRomanizer).
     */
    class Romanizing {
        val overrides = MutableStateFlow<Map<String, Boolean>>(emptyMap())
        val needsJapanese: StateFlow<Boolean> = MutableStateFlow(false)
    }

    /** The phone's library, as far as the ambient frost reads it (its most recent song's cover when nothing plays). */
    class RecentSongs {
        val recent = MutableStateFlow<List<Song>>(emptyList())
    }
}

/** Parts that only reach the network when asked: built when a container wasn't given its own (tests, previews). */
private object OfflineParts {
    private val http by lazy {
        okhttp3.OkHttpClient.Builder().addInterceptor { throw java.io.IOException("offline") }.build()
    }
    fun lyrics(): LyricsRepository {
        val settings = { AppSettings() }
        val ytm = com.prism.music.data.innertube.YouTubeMusic(com.prism.music.data.innertube.InnerTube(http, settings))
        return LyricsRepository(http, com.prism.music.data.db.MemoryLyricsDao(), ytm, settings)
    }
    fun translator(): LyricsTranslator = LyricsTranslator(http)
}

/** The phone's way from a Context to the app's parts; only the shared recap worker names it, and it never runs here. */
val android.content.Context.container: AppContainer
    get() = error("The phone's background jobs don't run on the desktop")
