package com.prism.music.data.prefs

import com.prism.music.core.CoreStrings
import com.prism.music.core.CoreText

/*
 * The settings :core reads, and the two settings types it needs, kept in the package they always had so nothing that
 * imports them changed. The phone's AppSettings (app/.../prefs/Settings.kt, with everything else) implements
 * [CoreSettings]; the desktop has its own.
 */

/** The sign-in and region every YouTube request goes out with ([com.prism.music.data.innertube.InnerTube]). */
interface AccountSettings {
    /** The signed-in browser cookies; empty when signed out. Never logged. */
    val cookie: String
    /** Which of the browser's signed-in accounts (X-Goog-AuthUser). */
    val authUser: Int
    val visitorData: String
    /** The account's data sync id ("channel||user", a brand channel's first). */
    val dataSyncId: String
    /** The content country picked in Settings (two letters), or empty for the device's. */
    val contentCountry: String
    val isLoggedIn: Boolean
}

/** What [com.prism.music.data.lyrics.LyricsRepository] goes by. */
interface LyricsSettings {
    /** The sources to ask, in the listener's order (only those switched on). */
    val lyricsSources: List<LyricsSource>
    val skipCensored: Boolean
    val preferSynced: Boolean
    /** Lyrics from the song's own file's tags count (#344). */
    val embeddedLyrics: Boolean
}

/** What [com.prism.music.data.stream.StreamResolver] goes by. */
interface StreamSettings : AccountSettings {
    val audioQuality: AudioQuality
    val cellularQuality: AudioQuality
    val lossless: Boolean
    val dataSaver: Boolean
    val premiumStream: Boolean
    val videoMaxHeight: Int
}

/** Every setting :core reads. */
interface CoreSettings : StreamSettings, LyricsSettings

/** Where the settings stand now (the phone's SettingsRepository). */
interface CurrentSettings {
    val current: CoreSettings
}

enum class AudioQuality(private val text: CoreText) {
    HIGH(CoreText.HIGH), NORMAL(CoreText.NORMAL), LOW(CoreText.LOW);

    val label: String get() = CoreStrings.text(text)
}

/** Where lyrics come from; [detail] says what each is good for, in Settings → Lyrics → Sources (#51). */
enum class LyricsSource(private val labelText: CoreText?, private val detailText: CoreText, private val brand: String? = null) {
    APPLE(CoreText.BETTER_LYRICS, CoreText.APPLE_MUSIC_S_LYRICS_WORD_BY),
    LYRICSPLUS(CoreText.LYRICSPLUS, CoreText.APPLE_MUSIC_MUSIXMATCH_AND_SPOTIFY_S),
    BINI(CoreText.BINI, CoreText.BINI_DETAIL),
    QQ(CoreText.QQ_PORTATO, CoreText.QQ_MUSIC_WORD_BY_WORD_THE),
    LRCLIB(null, CoreText.OPEN_LYRICS_DATABASE_LINE_BY_LINE, brand = "LRCLIB"),
    NETEASE(CoreText.NETEASE, CoreText.NETEASE_CLOUD_MUSIC_WORD_BY_WORD),
    KUGOU(CoreText.KUGOU, CoreText.KUGOU_WORD_BY_WORD_MANY_ASIAN),
    UNISON(CoreText.UNISON, CoreText.LYRICS_LISTENERS_SUBMIT_FEW_SONGS_SO),
    YTMUSIC(CoreText.LYRICS_SOURCE_YTM, CoreText.LYRICFIND_LINES_OR_PLAIN),
    GENIUS(CoreText.GENIUS, CoreText.PLAIN_TEXT_ALSO_FILLS_IN_STARRED),
    /** #344 (1.8.2): the lyrics in the song's own file's tags. Off until asked for (AppSettings.lyricsSourceOn). Keep it last in defaultLyricsOrder. */
    EMBEDDED(CoreText.YOUR_MUSIC_FILES, CoreText.THE_LYRICS_SAVED_INSIDE_THE_SONG_S_FILE),
    /** 1.8.9 (S1): synced line by line by the listener on this phone; per-song only, not in defaultLyricsOrder. */
    USER(CoreText.SYNCED_BY_YOU, CoreText.LYRICS_YOU_SYNCED_ON_THIS_PHONE);

    /** Its name as shown; [brand]s are the same in every language. */
    val label: String get() = brand ?: CoreStrings.text(labelText!!)
    val detail: String get() = CoreStrings.text(detailText)
}
