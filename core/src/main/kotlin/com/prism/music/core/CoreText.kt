package com.prism.music.core

/**
 * Every word :core shows, by its name in Prism's strings.xml ([key]), with the English (res/values) as [english]: what a
 * plain JVM shows when no [CoreStrings.source] is set (unit tests). The phone app looks each one up in the listener's
 * language through its own R.string table (`AndroidCoreText` in `CoreWiring.kt`); `CoreTextTest` there checks every [english] against
 * strings.xml, so this list can't drift from it. A new string :core needs: add it to strings.xml (and its translations)
 * as any other, then here, then to the app's table.
 */
enum class CoreText(val key: String, val english: String) {
    ALBUMS("albums", "Albums"),
    APPLE_MUSIC_MUSIXMATCH_AND_SPOTIFY_S("apple_music_musixmatch_and_spotify_s", "Apple Music, Musixmatch and Spotify's · word by word"),
    APPLE_MUSIC_S_LYRICS_WORD_BY("apple_music_s_lyrics_word_by", "Apple Music's lyrics · word by word"),
    ARTISTS("artists", "Artists"),
    BETTER_LYRICS("better_lyrics", "Better Lyrics"),
    BINI("bini", "Bini"),
    BINI_DETAIL("bini_detail", "Apple Music's lyrics · word by word, matched another way"),
    COMMUNITY_PLAYLISTS("community_playlists", "Community playlists"),
    COULDN_T_LOAD_THIS_TRACK("couldn_t_load_this_track", "Couldn't load this track"),
    COULDN_T_READ_THIS_TRACK_S("couldn_t_read_this_track_s", "Couldn't read this track's stream"),
    COULDN_T_UNLOCK_THIS_TRACK_S("couldn_t_unlock_this_track_s", "Couldn't unlock this track's stream"),
    EPISODES("episodes", "Episodes"),
    FEATURED_PLAYLISTS("featured_playlists", "Featured playlists"),
    GENIUS("genius", "Genius"),
    GOOGLE_TRANSLATE_ISN_T_ANSWERING_RIGHT("google_translate_isn_t_answering_right", "Google Translate isn't answering right now"),
    HIGH("high", "High"),
    KIND_ALBUM("kind_album", "Album"),
    KIND_ARTIST("kind_artist", "Artist"),
    KIND_EP("kind_ep", "EP"),
    KIND_EPISODE("kind_episode", "Episode"),
    KIND_PLAYLIST("kind_playlist", "Playlist"),
    KIND_PODCAST("kind_podcast", "Podcast"),
    KIND_PROFILE("kind_profile", "Profile"),
    KIND_SINGLE("kind_single", "Single"),
    KIND_SONG("kind_song", "Song"),
    KIND_STATION("kind_station", "Station"),
    KIND_VIDEO("kind_video", "Video"),
    KUGOU("kugou", "KuGou"),
    KUGOU_WORD_BY_WORD_MANY_ASIAN("kugou_word_by_word_many_asian", "Word by word · many Asian songs"),
    LIVE("live", "Live"),
    LOW("low", "Low"),
    LYRICFIND_LINES_OR_PLAIN("lyricfind_lines_or_plain", "Lines or plain text"),
    LYRICS_LISTENERS_SUBMIT_FEW_SONGS_SO("lyrics_listeners_submit_few_songs_so", "Lyrics listeners submit · few songs so far"),
    LYRICS_SOURCE_YTM("lyrics_source_ytm", "YouTube Music (LyricFind)"),
    LYRICS_YOU_SYNCED_ON_THIS_PHONE("lyrics_you_synced_on_this_phone", "Lyrics you synced on this phone"),
    LYRICSPLUS("lyricsplus", "LyricsPlus"),
    NETEASE("netease", "NetEase"),
    NETEASE_CLOUD_MUSIC_WORD_BY_WORD("netease_cloud_music_word_by_word", "NetEase Cloud Music · word by word"),
    NO_AUDIO_STREAM("no_audio_stream", "No audio stream"),
    NO_PLAYABLE_AUDIO_STREAM_WAS_FOUND("no_playable_audio_stream_was_found", "No playable audio stream was found"),
    NORMAL("normal", "Normal"),
    OPEN_LYRICS_DATABASE_LINE_BY_LINE("open_lyrics_database_line_by_line", "Open lyrics database · line by line"),
    PLAIN_TEXT_ALSO_FILLS_IN_STARRED("plain_text_also_fills_in_starred", "Plain text · also fills in starred-out words"),
    PODCASTS("podcasts", "Podcasts"),
    QQ_MUSIC_WORD_BY_WORD_THE("qq_music_word_by_word_the", "Word by word · the most Chinese songs"),
    QQ_PORTATO("qq_portato", "QQ Music"),
    SIGN_IN_TO_PLAY_AGE_RESTRICTED("sign_in_to_play_age_restricted", "Sign in to play age-restricted songs"),
    SONGS("songs", "Songs"),
    SYNCED_BY_YOU("synced_by_you", "Synced by you"),
    THE_LYRICS_SAVED_INSIDE_THE_SONG_S_FILE("the_lyrics_saved_inside_the_song_s_file", "The lyrics saved inside the song's file"),
    THIS_LIVE_STREAM_CAN_T_BE("this_live_stream_can_t_be", "This live stream can't be played"),
    THIS_SONG_NEEDS_YOUTUBE_MUSIC_PREMIUM("this_song_needs_youtube_music_premium", "This song needs YouTube Music Premium: sign in with a Premium account to play it"),
    TOP_RESULTS("top_results", "Top results"),
    TRANSLATE_RETURNED_HTTP("translate_returned_http", "Translate returned HTTP %1\$s"),
    UNISON("unison", "Unison"),
    VIDEOS("videos", "Videos"),
    YOUR_MUSIC_FILES("your_music_files", "Your music files"),
    YOUTUBE_IS_LIMITING_PLAYBACK("youtube_is_limiting_playback", "YouTube is limiting playback on this network right now. Try again in a while, switch networks (or turn off a VPN), or sign in."),
}

/** Plurals :core shows, as [CoreText] (English: [one] for 1, [other] for the rest). */
enum class CorePlural(val key: String, val one: String, val other: String) {
    N_SONGS("n_songs", "%d song", "%d songs"),
}
