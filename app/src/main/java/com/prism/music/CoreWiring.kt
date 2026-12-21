package com.prism.music

import android.content.SharedPreferences
import android.util.Log
import com.prism.music.core.CoreLog
import com.prism.music.core.CorePlural
import com.prism.music.core.CoreStrings
import com.prism.music.core.CoreText
import com.prism.music.core.KeyValueStore
import com.prism.music.playback.AudioDiagnostics

/**
 * The phone's side of :core's seams (1.9.0 desktop plan, D1): its text through [tr] (so in the listener's language, as
 * every other word), its logs to Logcat and [AudioDiagnostics]. [install] runs first thing in PrismApp.onCreate, and
 * again wherever the phone makes :core's objects (harmless: it only sets two fields), so tests on a plain Application
 * get the same.
 */
object CoreWiring {
    fun install() {
        if (CoreStrings.source !== AndroidCoreText) CoreStrings.source = AndroidCoreText
        if (CoreLog.sink !== AndroidCoreLog) CoreLog.sink = AndroidCoreLog
    }
}

/** :core's words in the listener's language, from the phone's own strings ([tr], [trp]). */
object AndroidCoreText : CoreStrings.Source {
    override fun text(text: CoreText, args: Array<out Any?>): String =
        if (args.isEmpty()) tr(stringId(text)) else tr(stringId(text), *args)

    override fun plural(plural: CorePlural, n: Int, args: Array<out Any?>): String = trp(pluralId(plural), n, *args)

    /** [text]'s string in res/values (`CoreTextTest` checks each one's English is [CoreText.english]). */
    fun stringId(text: CoreText): Int = when (text) {
        CoreText.ALBUMS -> R.string.albums
        CoreText.APPLE_MUSIC_MUSIXMATCH_AND_SPOTIFY_S -> R.string.apple_music_musixmatch_and_spotify_s
        CoreText.APPLE_MUSIC_S_LYRICS_WORD_BY -> R.string.apple_music_s_lyrics_word_by
        CoreText.ARTISTS -> R.string.artists
        CoreText.BETTER_LYRICS -> R.string.better_lyrics
        CoreText.BINI -> R.string.bini
        CoreText.BINI_DETAIL -> R.string.bini_detail
        CoreText.COMMUNITY_PLAYLISTS -> R.string.community_playlists
        CoreText.COULDN_T_LOAD_THIS_TRACK -> R.string.couldn_t_load_this_track
        CoreText.COULDN_T_READ_THIS_TRACK_S -> R.string.couldn_t_read_this_track_s
        CoreText.COULDN_T_UNLOCK_THIS_TRACK_S -> R.string.couldn_t_unlock_this_track_s
        CoreText.EPISODES -> R.string.episodes
        CoreText.FEATURED_PLAYLISTS -> R.string.featured_playlists
        CoreText.GENIUS -> R.string.genius
        CoreText.GOOGLE_TRANSLATE_ISN_T_ANSWERING_RIGHT -> R.string.google_translate_isn_t_answering_right
        CoreText.HIGH -> R.string.high
        CoreText.KIND_ALBUM -> R.string.kind_album
        CoreText.KIND_ARTIST -> R.string.kind_artist
        CoreText.KIND_EP -> R.string.kind_ep
        CoreText.KIND_EPISODE -> R.string.kind_episode
        CoreText.KIND_PLAYLIST -> R.string.kind_playlist
        CoreText.KIND_PODCAST -> R.string.kind_podcast
        CoreText.KIND_PROFILE -> R.string.kind_profile
        CoreText.KIND_SINGLE -> R.string.kind_single
        CoreText.KIND_SONG -> R.string.kind_song
        CoreText.KIND_STATION -> R.string.kind_station
        CoreText.KIND_VIDEO -> R.string.kind_video
        CoreText.KUGOU -> R.string.kugou
        CoreText.KUGOU_WORD_BY_WORD_MANY_ASIAN -> R.string.kugou_word_by_word_many_asian
        CoreText.LIVE -> R.string.live
        CoreText.LOW -> R.string.low
        CoreText.LYRICFIND_LINES_OR_PLAIN -> R.string.lyricfind_lines_or_plain
        CoreText.LYRICS_LISTENERS_SUBMIT_FEW_SONGS_SO -> R.string.lyrics_listeners_submit_few_songs_so
        CoreText.LYRICS_SOURCE_YTM -> R.string.lyrics_source_ytm
        CoreText.LYRICS_YOU_SYNCED_ON_THIS_PHONE -> R.string.lyrics_you_synced_on_this_phone
        CoreText.LYRICSPLUS -> R.string.lyricsplus
        CoreText.NETEASE -> R.string.netease
        CoreText.NETEASE_CLOUD_MUSIC_WORD_BY_WORD -> R.string.netease_cloud_music_word_by_word
        CoreText.NO_AUDIO_STREAM -> R.string.no_audio_stream
        CoreText.NO_PLAYABLE_AUDIO_STREAM_WAS_FOUND -> R.string.no_playable_audio_stream_was_found
        CoreText.NORMAL -> R.string.normal
        CoreText.OPEN_LYRICS_DATABASE_LINE_BY_LINE -> R.string.open_lyrics_database_line_by_line
        CoreText.PLAIN_TEXT_ALSO_FILLS_IN_STARRED -> R.string.plain_text_also_fills_in_starred
        CoreText.PODCASTS -> R.string.podcasts
        CoreText.QQ_MUSIC_WORD_BY_WORD_THE -> R.string.qq_music_word_by_word_the
        CoreText.QQ_PORTATO -> R.string.qq_portato
        CoreText.SIGN_IN_TO_PLAY_AGE_RESTRICTED -> R.string.sign_in_to_play_age_restricted
        CoreText.SONGS -> R.string.songs
        CoreText.SYNCED_BY_YOU -> R.string.synced_by_you
        CoreText.THE_LYRICS_SAVED_INSIDE_THE_SONG_S_FILE -> R.string.the_lyrics_saved_inside_the_song_s_file
        CoreText.THIS_LIVE_STREAM_CAN_T_BE -> R.string.this_live_stream_can_t_be
        CoreText.THIS_SONG_NEEDS_YOUTUBE_MUSIC_PREMIUM -> R.string.this_song_needs_youtube_music_premium
        CoreText.TOP_RESULTS -> R.string.top_results
        CoreText.TRANSLATE_RETURNED_HTTP -> R.string.translate_returned_http
        CoreText.UNISON -> R.string.unison
        CoreText.VIDEOS -> R.string.videos
        CoreText.YOUR_MUSIC_FILES -> R.string.your_music_files
        CoreText.YOUTUBE_IS_LIMITING_PLAYBACK -> R.string.youtube_is_limiting_playback
    }

    fun pluralId(plural: CorePlural): Int = when (plural) {
        CorePlural.N_SONGS -> R.plurals.n_songs
    }
}

/** :core's logs: the developer log to Logcat, diagnostics lines to [AudioDiagnostics] (only while it's on). */
object AndroidCoreLog : CoreLog.Sink {
    override fun info(tag: String, message: String) { Log.i(tag, message) }
    override fun warn(tag: String, message: String, error: Throwable?) { if (error != null) Log.w(tag, message, error) else Log.w(tag, message) }
    override fun diag(area: String, line: String) = AudioDiagnostics.log(area, line)
}

/** This SharedPreferences as :core's [KeyValueStore]; writes are apply()'d, as Prism always wrote these. */
fun SharedPreferences.asStore(): KeyValueStore = SharedPreferencesStore(this)

private class SharedPreferencesStore(val prefs: SharedPreferences) : KeyValueStore {
    override fun getString(key: String): String? = prefs.getString(key, null)
    override fun putString(key: String, value: String) = prefs.edit().putString(key, value).apply()
    override fun putAll(values: Map<String, String>) = prefs.edit().apply { values.forEach { (k, v) -> putString(k, v) } }.apply()
    override fun remove(key: String) = prefs.edit().remove(key).apply()
    override fun all(): Map<String, String> = prefs.all.mapNotNull { (k, v) -> (v as? String)?.let { k to it } }.toMap()
}
