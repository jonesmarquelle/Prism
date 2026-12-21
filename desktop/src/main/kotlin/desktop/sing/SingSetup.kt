package desktop.sing

import com.prism.music.data.innertube.SearchFilter
import com.prism.music.data.innertube.YouTubeMusic
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import com.prism.music.data.model.SongItem
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.recognize.Shazam
import com.prism.music.data.stream.StreamResolver
import desktop.player.DesktopPlayer
import desktop.player.PlayerController
import desktop.player.PlayerPrefs
import desktop.recognize.DesktopRecognizer
import desktop.recognize.JavaSoundMicrophone
import desktop.recognize.MicPrivacy
import desktop.recognize.RecognizeParts
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.io.File

/**
 * Sing (B44) and song recognition (B45) put together for the app (desktop.app's Main): Sing's model, engine and store
 * in the data folder, its step on the player's decks, its key on the player's pitch, and the songs it gets ready as
 * the player moves along; recognition with this computer's microphone, Shazam (the phone's client) and YouTube Music.
 */
object SingSetup {
    /** Sing on this computer: the model in `<data>/models`, the vocals in `<data>/sing`, songs fetched into `<data>/sing/cache`. */
    fun sing(
        dataDir: File, http: OkHttpClient, streamHttp: OkHttpClient, resolver: () -> StreamResolver?, settings: () -> AppSettings,
        playingId: () -> String?,
    ): SingParts {
        val model = SingModel(dataDir, http)
        val audio = StreamSongAudio(resolver, streamHttp, File(dataDir, "sing/cache"))
        val sing = DesktopSing(
            dataDir, audio, OrtNetworks(model),
            prefs = { settings().let { DesktopSing.Prefs(alwaysReady = it.singAlwaysReady, roomMb = it.singCacheMb) } },
            playingId = playingId,
        )
        return SingParts(sing, model)
    }

    /**
     * The player's settings with Sing's key: while Sing is on, songs play in its key (−6…+6) instead of the song pitch
     * picked under Playback (the phone's singPitch). The player reads them each tick and moves the pitch from where it is.
     */
    fun withSing(p: PlayerPrefs, sing: DesktopSing?): PlayerPrefs =
        if (sing != null && sing.onNow) p.copy(semitones = sing.semitones.value) else p

    /**
     * Sing on [player]: its step on both decks (the voice taken out before speed and pitch), and the playing song and
     * the next got ready whenever Sing is on (or "Get songs ready while Sing is off" is). Closing it lets go of both.
     */
    fun attach(parts: SingParts, player: PlayerController, settings: StateFlow<AppSettings>, scope: CoroutineScope): AutoCloseable {
        val sing = parts.sing
        val desktop = player as? DesktopPlayer
        // Each deck its own step: a step follows one song at a time (a crossfade plays two).
        val stages = if (desktop == null) emptyMap() else desktop.engine.decks.associateWith { deck ->
            VocalStage(sing, { key -> desktop.songOfKey(key)?.takeIf { sing.canSing(it) }?.id }, desktop.engine.rate).also { deck.songStage = it }
        }
        val upcoming = player.state.map { s -> listOfNotNull(s.current, s.queue.getOrNull(s.index + 1)) }
            .distinctUntilChanged { a, b -> a.map { it.id } == b.map { it.id } }
        val job: Job = scope.launch {
            combine(upcoming, sing.on, settings.map { it.singAlwaysReady }.distinctUntilChanged()) { songs, on, ahead -> Triple(songs, on, ahead) }
                .collect { (songs, on, ahead) -> if (on || ahead) sing.prepare(songs) }
        }
        return AutoCloseable {
            job.cancel()
            stages.forEach { (deck, stage) -> if (deck.songStage === stage) deck.songStage = null; stage.close() }
            sing.close()
        }
    }

    /** Song recognition with this computer's microphone (opened only when the listener asks), Shazam and YouTube Music. */
    fun recognize(
        http: OkHttpClient, ytm: YouTubeMusic, history: () -> com.prism.music.data.db.RecognitionDao?, player: PlayerController,
        scope: CoroutineScope, browse: (String) -> Unit,
    ): RecognizeParts {
        val shazam = Shazam(http)
        val recognizer = DesktopRecognizer(
            microphone = JavaSoundMicrophone(),
            lookup = shazam::recognize,
            findSong = { m ->
                val results = ytm.search("${m.title} ${m.artist}", SearchFilter.SONGS).items.filterIsInstance<SongItem>().map { it.song }.take(10)
                DesktopRecognizer.pick(m, results)
            },
            history = history,
            scope = scope,
            playing = { player.state.value.playing },
            setPlaying = { if (it) player.play() else player.pause() },
        )
        return RecognizeParts(
            recognizer,
            history = { history()?.historyFlow() ?: flowOf(emptyList<com.prism.music.data.db.RecognitionEntity>()) },
            play = { song, ms -> player.playQueue(listOf(song), 0, ms) },
            playId = { id, title, artist -> player.playQueue(listOf(Song(id, title, listOf(ArtistRef(artist, null)))), 0) },
            openMicSettings = { browse(MicPrivacy.SETTINGS_URI) },
        )
    }
}
